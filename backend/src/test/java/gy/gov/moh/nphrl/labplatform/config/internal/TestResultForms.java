package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProjection;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;

/**
 * {@link ResultForms} over the configuration files on the class path, for tests of other packages that need the real
 * form validation without a database (test sources only; main-application plan S5.7). {@link #validate} compiles the
 * version's schema with the application's own dialect ({@link FormSchemaDialect}) and normalises errors exactly as
 * {@link ResultFormsAdapter} does, so a row is judged as typed entry judges it. The ids are made-up, fixed per name, and
 * equal to {@link TestImportProfiles}'s, so a profile and its form agree.
 */
public final class TestResultForms implements ResultForms {

    private final ConfigFiles config = new ConfigFileReader(
                    new org.springframework.core.io.support.PathMatchingResourcePatternResolver(), "classpath:config/")
            .read();
    private final Map<UUID, FormVersion> versions = new ConcurrentHashMap<>();
    private final AtomicInteger validations = new AtomicInteger();

    /** Every call of {@link #validate} so far (a test proves the validation ran). */
    public int validations() {
        return validations.get();
    }

    /** The current form of {@code test} in {@code department} (by code); the department id is ignored. */
    public ResultForm form(String department, String test) {
        TestFile file = config.department(department)
                .flatMap(departmentFile -> departmentFile.test(test))
                .orElseThrow(() -> new IllegalArgumentException("no configured test"));
        FormVersion current = file.current();
        UUID schemaId = id(department + "/" + test + "/v" + current.version());
        versions.put(schemaId, current);
        return new ResultForm(
                id(department + "/" + test),
                test,
                file.name(),
                file.resultType() == ResultType.NUMERIC,
                current.unit(),
                current.displayDecimals(),
                schemaId,
                current.version(),
                file.valueField(),
                file.interpretationField(),
                file.isolatesField(),
                current.ranges(),
                current.plausibleRange(),
                file.retired());
    }

    @Override
    public Optional<ResultForm> currentForm(UUID departmentId, String testCode) {
        throw new UnsupportedOperationException("use form(department, test)");
    }

    @Override
    public boolean hasVersion(UUID departmentId, UUID testDefinitionId, int version) {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<AttributeError> validate(ResultForm form, JsonNode attributes) {
        validations.incrementAndGet();
        FormVersion version = versions.get(form.formSchemaId());
        if (version == null) {
            throw new IllegalArgumentException("form not made by form(department, test)");
        }
        return FormSchemaDialect.compile(version.schema()).validate(attributes).stream()
                .map(ResultFormsAdapter::normalised)
                .distinct()
                .sorted(Comparator.comparing(AttributeError::pointer).thenComparing(AttributeError::keyword))
                .toList();
    }

    @Override
    public ImportProjection importProjection(ResultForm form) {
        throw new UnsupportedOperationException();
    }

    @Override
    public TestLabels labels(UUID departmentId) {
        throw new UnsupportedOperationException();
    }

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }
}
