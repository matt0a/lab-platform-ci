package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FacilityFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.shared.SyntheticProfiles;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.ResourcePatternUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Loads the department configuration files into {@code test_definition} and {@code form_schema} at startup (plan
 * §2.7, step S1.7), before the web server accepts requests ({@link SmartInitializingSingleton} runs before the
 * server starts), in a {@code SystemScope("config-load")}: a named infrastructure entry point
 * ({@code DataAccessArchitectureTest} allow-list). One transaction: everything is written or nothing.
 *
 * <ul>
 *   <li>Departments are reference data (migration V4): a department file must match a seeded department by code,
 *       otherwise startup fails. Its name, sensitivity and {@code restricted} flag (S3b.1) are taken from the file.
 *       Conversely every department row needs its file (S3b.2): a row without one fails startup.
 *   <li>Tests are created or updated by (department, code): name, and for numeric tests unit and display decimals
 *       from the value field's {@code x-unit}/{@code x-decimals} of the current version (qualitative tests have
 *       none). A test's result type never changes.
 *   <li>Each form schema version is inserted once, with the SHA-256 of its canonical JSON ({@link gy.gov.moh.nphrl.labplatform.shared.CanonicalJson}; unchanged for published versions, D31).
 *       A version already in the database must have the same checksum: a published version is immutable, so a
 *       changed file fails startup with a fixed message naming the department, test and version. The version
 *       the department file references becomes current (saved first, then {@code useFormSchema}).
 *   <li>Facilities (S3b.2) are created or updated by code from {@code facilities.json}: name, region and active
 *       flag. A facility is never deleted (samples reference it): one stored in the database but missing from the
 *       file fails startup with a fixed message naming its code; set {@code "active": false} instead. The made-up
 *       facilities of the synthetic seed ({@code is_synthetic}, V30, D66) are left alone: they are not counted as
 *       missing from the file, but a file code equal to one of theirs fails startup, and outside the dev, demo and ci
 *       profiles any of them fails startup (a made-up facility belongs only where the seed runs).
 *   <li>Reference releases (main-application plan, stage 6, M6.1): {@link ReferenceReleaseLoader}'s one ordered path
 *       stores each release not yet stored, checks every stored one against its file and writes one audit row per
 *       release it stores ({@code REFERENCE_RELEASE_LOADED}), in this same transaction. Since M6.2 it also projects the
 *       antibiotic list ({@code antibiotics.json}, release 1 and later releases, S3b.13) onto {@code antibiotic}
 *       ({@link AntibioticProjection}): an antibiotic is never deleted, and one stored in the database but missing from
 *       the release it is checked against fails startup naming its code; set {@code "active": false} instead. Those
 *       events are published from
 *       {@link #afterSingletonsInstantiated()}, before the web server starts; {@code AuditLog}'s listener is registered
 *       by then, because Spring's {@code EventListenerMethodProcessor} registers every {@code @EventListener} in its own
 *       {@code afterSingletonsInstantiated}, whose bean definition is registered before any scanned component, and the
 *       early-event buffer is closed before singletons are created (Erratum 1 to 5e, E16). The run-time proof is
 *       {@code ReferenceReleaseLoaderIT}'s first case.
 *   <li>Idempotent: a restart with unchanged files writes nothing (no new rows, no version increments, no release and no
 *       audit row).
 * </ul>
 *
 * Afterwards the {@link ConfigCatalog} cache is replaced. Logs counts only.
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
    private final FacilityRepository facilities;
    private final ConfigCatalog catalog;
    private final ReferenceReleaseLoader releaseLoader;
    private final TransactionTemplate transaction;
    private final Environment environment;

    ConfigLoader(
            ConfigProperties properties,
            ResourceLoader resourceLoader,
            DepartmentRepository departments,
            TestDefinitionRepository tests,
            FormSchemaRepository schemas,
            FacilityRepository facilities,
            ConfigCatalog catalog,
            ReferenceReleaseLoader releaseLoader,
            PlatformTransactionManager transactionManager,
            Environment environment) {
        this.properties = properties;
        this.resourceLoader = resourceLoader;
        this.departments = departments;
        this.tests = tests;
        this.schemas = schemas;
        this.facilities = facilities;
        this.catalog = catalog;
        this.releaseLoader = releaseLoader;
        this.transaction = new TransactionTemplate(transactionManager);
        this.environment = environment;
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
        ConfigFiles files = new ConfigFileReader(
                        ResourcePatternUtils.getResourcePatternResolver(resourceLoader), properties.location())
                .read();
        LoadSummary summary = AccessContextHolder.callInSystemScope(SCOPE_REASON, () -> write(files));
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
     * filter refuses the first read of a department-owned table).
     */
    LoadSummary write(ConfigFiles files) {
        return Objects.requireNonNull(transaction.execute(status -> writeInTransaction(files)));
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
                    || department.isRestricted() != file.restricted()) {
                department.update(file.name(), file.sensitivity(), file.restricted());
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
        int facilitiesWritten = writeFacilities(files.facilities());
        // Main-application plan, stage 6: the one ordered path over every kind read as releases, in this same
        // transaction (its audit rows too). Since M6.2 the antibiotics are on it: their written count is the distinct
        // rows the path created, updated or restored across every release it processed (5e (a), "What the start
        // reports"). M6.3 moves the facilities onto it the same way.
        ReferenceReleaseLoader.Loaded loaded = releaseLoader.load(files, now);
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
     * Creates or updates every facility of the file by code; refuses (nothing written) if a stored real facility is
     * missing from the file. The seed's made-up facilities (D66) are left alone; refuses if a file code is one of
     * theirs, or if any exists outside the dev, demo and ci profiles. Returns how many were created or changed.
     */
    private int writeFacilities(List<FacilityFile> listed) {
        Map<String, Facility> stored = new HashMap<>();
        Set<String> synthetic = new TreeSet<>();
        facilities.findAll().forEach(facility -> {
            if (facility.isSynthetic()) {
                synthetic.add(facility.getCode());
            } else {
                stored.put(facility.getCode(), facility);
            }
        });
        if (!synthetic.isEmpty() && !syntheticFacilitiesAllowed(environment)) {
            throw new ConfigLoadException(SYNTHETIC_FACILITY_OUTSIDE_PROFILES);
        }
        for (FacilityFile file : listed) {
            if (synthetic.contains(file.code())) {
                throw new ConfigLoadException("Facility " + file.code() + " in " + ConfigFileReader.FACILITIES_FILE
                        + " has the code of a made-up facility of the synthetic seed. Choose another code.");
            }
        }
        for (String code : new TreeSet<>(stored.keySet())) {
            if (listed.stream().noneMatch(file -> file.code().equals(code))) {
                throw new ConfigLoadException("Facility " + code + " is in the database but missing from "
                        + ConfigFileReader.FACILITIES_FILE + ". Facilities are never removed (samples keep them): set"
                        + " \"active\": false to stop offering one.");
            }
        }
        int written = 0;
        for (FacilityFile file : listed) {
            Facility facility = stored.get(file.code());
            if (facility == null) {
                facilities.save(new Facility(file.code(), file.name(), file.region(), file.active()));
                written++;
            } else if (!facility.matches(file.name(), file.region(), file.active())) {
                facility.update(file.name(), file.region(), file.active());
                written++;
            }
        }
        return written;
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
