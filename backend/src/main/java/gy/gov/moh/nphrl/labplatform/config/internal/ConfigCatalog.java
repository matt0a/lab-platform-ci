package gy.gov.moh.nphrl.labplatform.config.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * The loaded configuration of each department, as the endpoints (and later result entry) need it: the tests that
 * are in the configuration files, their database ids, typed-column mapping and the current form schema version.
 *
 * <p>Caffeine cache keyed by department code, filled lazily from the database and evicted as a whole whenever the
 * {@link ConfigLoader} has run ({@link #replace}); the MVP loads at startup only. The cached value is the same
 * for every caller (configuration, not data, and no per-user filtering), so the key needs no department set. To
 * keep it that way, a value is only built after the caller's access to the department was established: the
 * department filter of the building transaction then includes it. {@link #department} refuses otherwise.
 */
@Component
class ConfigCatalog {

    private final TestDefinitionRepository tests;
    private final FormSchemaRepository schemas;
    private final Cache<String, DepartmentView> cache =
            Caffeine.newBuilder().maximumSize(64).build();

    private volatile ConfigFiles files;

    ConfigCatalog(TestDefinitionRepository tests, FormSchemaRepository schemas) {
        this.tests = tests;
        this.schemas = schemas;
    }

    /** Installs freshly loaded configuration and evicts every cached department. */
    void replace(ConfigFiles loaded) {
        this.files = loaded;
        cache.invalidateAll();
    }

    /**
     * The configuration of {@code department}, from the cache or built in the current transaction.
     *
     * @throws IllegalStateException outside a transaction, if the current scope cannot see the department (check
     *     access first), or if the configuration has not been loaded
     */
    DepartmentView department(Department department) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The config catalog is read inside a service transaction.");
        }
        if (!AccessContextHolder.require().canSeeDepartment(department.getId())) {
            throw new IllegalStateException("Check the caller's access to the department before reading its config.");
        }
        return cache.get(department.getCode(), code -> build(department));
    }

    /** The configuration files installed by the last load; empty before the first load. */
    Optional<ConfigFiles> files() {
        return Optional.ofNullable(files);
    }

    /** Number of cached departments (tests). */
    long cachedDepartments() {
        cache.cleanUp();
        return cache.estimatedSize();
    }

    private DepartmentView build(Department department) {
        ConfigFiles loaded = files;
        if (loaded == null) {
            throw new IllegalStateException("The department configuration has not been loaded.");
        }
        List<TestFile> configured =
                loaded.department(department.getCode()).map(DepartmentFile::tests).orElse(List.of()).stream()
                        .sorted(Comparator.comparing(TestFile::code))
                        .toList();
        List<TestView> views =
                configured.stream().map(test -> testView(department, test)).toList();
        return new DepartmentView(department.getId(), department.getCode(), department.getName(), views);
    }

    private TestView testView(Department department, TestFile file) {
        TestDefinition test = tests.findByDepartmentIdAndCode(department.getId(), file.code())
                .orElseThrow(() -> new IllegalStateException("A configured test is missing from the database."));
        FormSchema current = Optional.ofNullable(test.getCurrentFormSchemaId())
                .flatMap(schemas::findById)
                .filter(schema -> schema.getVersion() == file.currentVersion())
                .orElseThrow(() -> new IllegalStateException(
                        "The current form schema in the database differs from the configuration."));
        return new TestView(
                test.getId(),
                test.getCode(),
                test.getName(),
                file.retired(),
                test.getResultType(),
                test.getUnit(),
                test.getDisplayDecimals(),
                current.getId(),
                current.getVersion(),
                current.getSchema(),
                current.getUi(),
                file.valueField(),
                file.interpretationField(),
                file.isolatesField(),
                file.positiveValues(),
                file.excludeFromPositivityDenominator(),
                file.current().ranges(),
                file.current().plausibleRange());
    }

    /**
     * One department's configuration.
     *
     * @param tests the configured tests, ordered by code, retired ones included (S2.15: historical lookups, positivity
     *     rules of stored results)
     */
    record DepartmentView(UUID id, String code, String name, List<TestView> tests) {

        DepartmentView {
            tests = List.copyOf(tests);
        }

        /** The configured test {@code code}, retired or not. */
        Optional<TestView> test(String code) {
            return tests.stream().filter(test -> test.code().equals(code)).findFirst();
        }

        /** The tests offered for new results and QC runs: the configured tests that are not retired, by code. */
        List<TestView> activeTests() {
            return tests.stream().filter(test -> !test.retired()).toList();
        }
    }

    /**
     * One configured test with its current form schema version. {@code schema} and {@code ui} are shared by every
     * reader: never modify them (copy first).
     *
     * @param retired true for a retired test (S2.15): kept for its stored results, not offered for new ones
     * @param plausibleRange the value field's minimum and maximum in the current version (S2.16); null if none
     */
    record TestView(
            UUID id,
            String code,
            String name,
            boolean retired,
            ResultType resultType,
            String unit,
            Integer displayDecimals,
            UUID formSchemaId,
            int formSchemaVersion,
            JsonNode schema,
            JsonNode ui,
            String valueField,
            String interpretationField,
            String isolatesField,
            List<String> positiveValues,
            List<String> excludeFromPositivityDenominator,
            NumericRanges ranges,
            NumericRanges.Range plausibleRange) {}
}
