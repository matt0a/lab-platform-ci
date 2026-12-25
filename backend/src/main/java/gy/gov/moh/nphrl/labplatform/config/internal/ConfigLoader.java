package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ImportProfileReader.ProfileFile;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalogCache;
import gy.gov.moh.nphrl.labplatform.shared.SyntheticProfiles;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads the department configuration files into {@code test_definition} and {@code form_schema} at startup (plan
 * §2.7, step S1.7), before the web server accepts requests ({@link SmartInitializingSingleton} runs before the
 * server starts), in a {@code SystemScope("config-load")}: a named infrastructure entry point
 * ({@code DataAccessArchitectureTest} allow-list). One transaction: everything is written or nothing.
 *
 * <ul>
 *   <li>Departments are reference data (migration V4): a department file must match a seeded department by code,
 *       otherwise startup fails. Its name, sensitivity, {@code restricted} flag (S3b.1), {@code sealed} flag
 *       (main-application plan M3.6) and {@code identifiedView} flag (main-application plan M3.8) are taken from the
 *       file. Conversely every department row needs its file (S3b.2): a row without one fails startup.
 *   <li>Tests are created or updated by (department, code): name, and for numeric tests unit and display decimals
 *       from the value field's {@code x-unit}/{@code x-decimals} of the current version (qualitative tests have
 *       none). A test's result type never changes.
 *   <li>Each form schema version is inserted once, with the SHA-256 of its canonical JSON ({@link gy.gov.moh.nphrl.labplatform.shared.CanonicalJson}; unchanged for published versions, D31).
 *       A version already in the database must have the same checksum: a published version is immutable, so a
 *       changed file fails startup with a fixed message naming the department, test and version. The version
 *       the department file references becomes current (saved first, then {@code useFormSchema}).
 *   <li>Reference releases (main-application plan, stage 6, M6.1): {@link ReferenceReleaseLoader}'s one ordered path
 *       stores each release not yet stored, checks every stored one against its file and writes one audit row per
 *       release it stores ({@code REFERENCE_RELEASE_LOADED}), in this same transaction. Since M6.2 it also projects the
 *       antibiotic list ({@code antibiotics.json}, S3b.13) onto {@code antibiotic} ({@link AntibioticProjection}), and
 *       since M6.3 the facility list ({@code facilities.json}, S3b.2) onto {@code facility}
 *       ({@link FacilityProjection}). Neither is ever deleted: one stored in the database but missing from the release
 *       it is checked against fails startup naming its code; set {@code "active": false} instead. The made-up
 *       facilities of the synthetic seed ({@code is_synthetic}, V30, D66) are left alone: they are not counted as
 *       missing, but a release code equal to one of theirs fails startup, and outside the dev, demo and ci profiles any
 *       of them fails startup (a made-up facility belongs only where the seed runs). The release events are published
 *       from {@link #afterSingletonsInstantiated()}, before the web server starts; {@code AuditLog}'s listener is
 *       registered by then, because Spring's {@code EventListenerMethodProcessor} registers every {@code @EventListener} in its own
 *       {@code afterSingletonsInstantiated}, whose bean definition is registered before any scanned component, and the
 *       early-event buffer is closed before singletons are created (Erratum 1 to 5e, E16). The run-time proof is
 *       {@code ReferenceReleaseLoaderIT}'s first case.
 *   <li>Idempotent: a restart with unchanged files writes nothing (no new rows, no version increments, no release and no
 *       audit row).
 * </ul>
 *
 * Afterwards the {@link ConfigCatalog} cache is replaced. Once the write of the department rows has committed, the
 * identity module's cached department catalog is dropped ({@link DepartmentCatalogCache}; unit M3-U3, review 1,
 * finding 9), so the next access context reads the flags just written. Logs counts only.
 */
@Component
@EnableConfigurationProperties(ConfigProperties.class)
class ConfigLoader implements SmartInitializingSingleton {

    static final String SCOPE_REASON = "config-load";

    static final String SYNTHETIC_FACILITY_OUTSIDE_PROFILES = "The database holds a made-up facility of the synthetic"
            + " seed, which only the dev, demo and ci profiles may hold. Use a database without synthetic data.";

    private static final Logger log = LoggerFactory.getLogger(ConfigLoader.class);

    private final ConfigProperties properties;
    private final ResourceLoader resourceLoader;
    private final DepartmentRepository departments;
    private final TestDefinitionRepository tests;
    private final FormSchemaRepository schemas;
    private final ConfigCatalog catalog;
    private final ReferenceReleaseLoader releaseLoader;
    private final TransactionTemplate transaction;
    private final ImportProfilesCatalog importProfiles;
    private final DepartmentCatalogCache departmentCatalog;

    ConfigLoader(
            ConfigProperties properties,
            ResourceLoader resourceLoader,
            DepartmentRepository departments,
            TestDefinitionRepository tests,
            FormSchemaRepository schemas,
            ConfigCatalog catalog,
            ReferenceReleaseLoader releaseLoader,
            PlatformTransactionManager transactionManager,
            ImportProfilesCatalog importProfiles,
            DepartmentCatalogCache departmentCatalog) {
        this.properties = properties;
        this.resourceLoader = resourceLoader;
        this.departments = departments;
        this.tests = tests;
        this.schemas = schemas;
        this.catalog = catalog;
        this.releaseLoader = releaseLoader;
        this.transaction = new TransactionTemplate(transactionManager);
        this.importProfiles = importProfiles;
        this.departmentCatalog = departmentCatalog;
    }

    @Override
    public void afterSingletonsInstantiated() {
        load();
    }

    /**
     * Reads and validates the files, writes them in a system scope and replaces the catalog.
     *
     * @throws ConfigLoadException if the files are invalid or contradict the database (nothing is written)
     */
    LoadSummary load() {
        ResourcePatternResolver resolver = ResourcePatternUtils.getResourcePatternResolver(resourceLoader);
        ConfigFiles files = new ConfigFileReader(resolver, properties.location()).read();
        // Stage 5, S5.4: the import profiles are checked against the files before anything is written.
        List<ProfileFile> profiles = new ImportProfileReader(resolver, properties.location()).read(files);
        LoadSummary summary = AccessContextHolder.callInSystemScope(SCOPE_REASON, () -> {
            LoadSummary written = write(files);
            installImportProfiles(files, profiles);
            return written;
        });
        catalog.replace(files);
        log.info(
                "Department configuration loaded: {} departments, {} tests ({} new), {} new form schema versions,"
                        + " {} facilities ({} new or changed), {} antibiotics ({} new or changed)",
                summary.departments(),
                summary.tests(),
                summary.newTests(),
                summary.newVersions(),
                summary.facilities(),
                summary.facilitiesWritten(),
                summary.antibiotics(),
                summary.antibioticsWritten());
        return summary;
    }

    /**
     * Writes {@code files} in one transaction under the current scope (no scope: fails closed, the department
     * filter refuses the first read of a department-owned table). When that transaction commits (the loader's own, or
     * the caller's if one is running), the identity module's cached department catalog is dropped, so the next access
     * context reads the department flags just written, not a catalog read before them (unit M3-U3, review 1, finding
     * 9). A rolled-back write drops nothing: the cached catalog is then still the database's.
     */
    LoadSummary write(ConfigFiles files) {
        return Objects.requireNonNull(transaction.execute(status -> {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    departmentCatalog.forget();
                }
            });
            return writeInTransaction(files);
        }));
    }

    /**
     * Resolves the department and test ids of the configured tests (written just before, in the same system scope) and
     * installs the checked import profiles with them (S5.4), so that a lookup at request time reads no database.
     */
    private void installImportProfiles(ConfigFiles files, List<ProfileFile> profiles) {
        Map<String, UUID> departmentIds = new HashMap<>();
        Map<String, UUID> testIds = new HashMap<>();
        transaction.executeWithoutResult(status -> {
            for (DepartmentFile file : files.departments()) {
                Department department = departments.findByCode(file.code()).orElseThrow();
                departmentIds.put(file.code(), department.getId());
                for (TestFile test : file.tests()) {
                    tests.findByDepartmentIdAndCode(department.getId(), test.code())
                            .ifPresent(stored -> testIds.put(file.code() + "/" + test.code(), stored.getId()));
                }
            }
        });
        importProfiles.install(profiles, files, departmentIds, testIds);
    }

    private LoadSummary writeInTransaction(ConfigFiles files) {
        Instant now = Instant.now();
        checkEveryDepartmentHasAFile(files);
        int newTests = 0;
        int newVersions = 0;
        for (DepartmentFile file : files.departments()) {
            Department department = departments
                    .findByCode(file.code())
                    .orElseThrow(() -> new ConfigLoadException("departments/" + file.code() + ".json describes a"
                            + " department that does not exist. Departments are reference data (migration V4)."));
            if (!department.getName().equals(file.name())
                    || department.getSensitivity() != file.sensitivity()
                    || department.isRestricted() != file.restricted()
                    || department.isSealed() != file.sealed()
                    || department.isIdentifiedView() != file.identifiedView()) {
                department.update(
                        file.name(), file.sensitivity(), file.restricted(), file.sealed(), file.identifiedView());
            }
            for (TestFile testFile : file.tests()) {
                TestDefinition test = tests.findByDepartmentIdAndCode(department.getId(), testFile.code())
                        .orElse(null);
                if (test == null) {
                    test = tests.save(newTest(department, testFile));
                    newTests++;
                } else {
                    updateTest(file.code(), test, testFile);
                }
                newVersions += writeVersions(file.code(), test, testFile, now);
            }
        }
        // Main-application plan, stage 6: the one ordered path over every kind read as releases, in this same
        // transaction (its audit rows too). Since M6.2 the antibiotics and since M6.3 the facilities are on it: each
        // written count is the distinct rows the path created, updated or restored across every release it processed
        // (5e (a), "What the start reports").
        ReferenceReleaseLoader.Loaded loaded = releaseLoader.load(files, now);
        int facilitiesWritten = loaded.written()
                .getOrDefault(ReferenceKind.FACILITIES, Set.of())
                .size();
        int antibioticsWritten = loaded.written()
                .getOrDefault(ReferenceKind.ANTIBIOTICS, Set.of())
                .size();
        return new LoadSummary(
                files.departments().size(),
                files.testCount(),
                newTests,
                newVersions,
                files.facilities().size(),
                facilitiesWritten,
                files.antibiotics().antibiotics().size(),
                antibioticsWritten);
    }

    /**
     * Whether made-up facilities of the synthetic seed may exist under {@code environment}'s profiles: dev, demo or
     * ci, and never prod: the seed's own rule, {@link SyntheticProfiles} (plan Amendment 27, Errata 1, E6).
     */
    static boolean syntheticFacilitiesAllowed(Environment environment) {
        return SyntheticProfiles.allow(environment);
    }

    /**
     * Every department row needs its file (privacy review S3b.2, S5): without one a department would fall back to the
     * permissive defaults (on the hub, no facility required), so a department added by a migration without its file
     * stops startup instead. Checked before anything is written.
     */
    private void checkEveryDepartmentHasAFile(ConfigFiles files) {
        departments.findAll().stream()
                .map(Department::getCode)
                .sorted()
                .filter(code -> files.department(code).isEmpty())
                .findFirst()
                .ifPresent(code -> {
                    throw new ConfigLoadException("Department " + code + " has no configuration file (departments/"
                            + code + ".json). Every department needs one.");
                });
    }

    private static TestDefinition newTest(Department department, TestFile file) {
        if (file.resultType() == ResultType.NUMERIC) {
            FormVersion current = file.current();
            return TestDefinition.numeric(
                    department.getId(), file.code(), file.name(), current.unit(), current.displayDecimals());
        }
        return TestDefinition.qualitative(department.getId(), file.code(), file.name());
    }

    private static void updateTest(String department, TestDefinition test, TestFile file) {
        if (test.getResultType() != file.resultType()) {
            throw new ConfigLoadException("The result type of an existing test cannot change: department " + department
                    + ", test " + file.code() + ".");
        }
        if (!test.getName().equals(file.name())) {
            test.rename(file.name());
        }
        if (file.resultType() == ResultType.NUMERIC) {
            test.updateNumericDisplay(file.current().unit(), file.current().displayDecimals());
        }
    }

    /** Inserts the versions not yet stored, checks the stored ones, sets the current one; returns how many new. */
    private int writeVersions(String department, TestDefinition test, TestFile file, Instant now) {
        Map<Integer, FormSchema> stored = new TreeMap<>();
        schemas.findByTestDefinitionIdOrderByVersionAsc(test.getId())
                .forEach(schema -> stored.put(schema.getVersion(), schema));
        for (int version : stored.keySet()) {
            if (!file.versions().containsKey(version)) {
                throw new ConfigLoadException("Form schema version " + version + " is in the database but its files"
                        + " are missing: department " + department + ", test " + file.code() + ". Published"
                        + " versions stay on disk.");
            }
        }
        int inserted = 0;
        FormSchema current = null;
        for (FormVersion version : file.versions().values()) {
            FormSchema schema = stored.get(version.version());
            if (schema == null) {
                schema = schemas.save(new FormSchema(
                        test, version.version(), version.schema(), version.ui(), version.checksum(), now));
                inserted++;
            } else if (!schema.getChecksum().equals(version.checksum())) {
                throw new ConfigLoadException("Published form schema changed: department " + department + ", test "
                        + file.code() + ", version " + version.version() + ". Its files no longer match the"
                        + " published copy in the database.");
            }
            if (version.version() == file.currentVersion()) {
                current = schema;
            }
        }
        if (!Objects.equals(
                test.getCurrentFormSchemaId(), Objects.requireNonNull(current).getId())) {
            test.useFormSchema(current);
        }
        return inserted;
    }

    /**
     * What a load did (counts only).
     *
     * @param facilities facilities in the file
     * @param facilitiesWritten facilities created or changed
     * @param antibiotics antibiotics in the file (S3b.13)
     * @param antibioticsWritten antibiotics created or changed
     */
    record LoadSummary(
            int departments,
            int tests,
            int newTests,
            int newVersions,
            int facilities,
            int facilitiesWritten,
            int antibiotics,
            int antibioticsWritten) {}
}
