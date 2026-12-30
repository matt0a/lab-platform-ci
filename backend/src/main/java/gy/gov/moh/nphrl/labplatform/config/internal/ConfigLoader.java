package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ImportProfileReader.ProfileFile;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalogCache;
import gy.gov.moh.nphrl.labplatform.shared.SyntheticProfiles;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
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
import tools.jackson.databind.JsonNode;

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
 *   <li>Since M6.4 the same path also projects the organism list ({@code reference/organisms.json}) onto
 *       {@code organism_group} and {@code organism} ({@link OrganismProjection}) and the resistance markers
 *       ({@code reference/markers.json}) onto {@code resistance_marker} and, one complete set per release,
 *       {@code resistance_marker_group} ({@link MarkerProjection}); organisms load before markers. Since M6.4b every
 *       release file's references to another code list are checked first by the one shared reference check
 *       ({@link ReferenceReleaseLoader}, over the declared table {@link ReferenceFields}). Stable rows are never deleted, as above.
 *   <li>Since M6.5, after the projection and in the same transaction, the start-up form check
 *       ({@link #checkFormsAgainstReleases}): every organism of every version of every test with an isolates field in
 *       its department's file is in the current organism release, or the start fails with a fixed message naming the
 *       form, the version and the code. Since M6.9e the same organism check also runs over every other stored form
 *       version whose stored schema holds an isolates group, in any department ({@link #checkStoredIsolateForms}).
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
        List<IsolateTest> isolateTests = new ArrayList<>();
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
                if (testFile.isolatesField() != null) {
                    isolateTests.add(new IsolateTest(file.code(), test, testFile));
                }
            }
        }
        // Main-application plan, stage 6: the one ordered path over every kind read as releases, in this same
        // transaction (its audit rows too). Since M6.2 the antibiotics and since M6.3 the facilities are on it: each
        // written count is the distinct rows the path created, updated or restored across every release it processed
        // (5e (a), "What the start reports").
        ReferenceReleaseLoader.Loaded loaded = releaseLoader.load(files, now);
        // Stage 6, M6.5, after the projection: every form version of every test in the files with an isolates field
        // against the current organism and antibiotic releases (what it leaves out: the method's note).
        checkFormsAgainstReleases(files, isolateTests);
        // Stage 6, M6.9e (decision D336 (1)): then the organisms of every other stored form version whose stored schema
        // holds an isolates group, in any department, whether or not its test is still in its department's file.
        checkStoredIsolateForms(files, isolateTests);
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

    /** A test whose form versions hold isolates (Microbiology's culture), as this load wrote it. */
    private record IsolateTest(String department, TestDefinition test, TestFile file) {}

    /**
     * Stage 6, step M6.5, after the projection of the reference releases: every organism code of every form version of
     * every test that is in its department's file with an isolates field is in the current organism release, and every
     * antibiotic on a panel of those versions is in the current antibiotic release. Those versions include every stored
     * version of such a test, because {@link #writeVersions} refuses a stored version whose files are missing. It covers
     * the isolates written before migration R5's key ("the organism key on isolates", added {@code NOT VALID}, never
     * validated by a migration): result entry and the seed take an isolate's organism code from a form version only, so
     * a form version's list inside the organism list puts every such code there too.
     *
     * <p>What it does not cover: a stored test that was dropped from its department's file (instead of retired), or
     * whose file lost its isolates field. Its stored versions are walked by {@link #checkStoredIsolateForms} instead
     * (register item 141; decision D336 (1), option (B); step M6.9e), for the organism half only.
     *
     * <p>The antibiotic half is defence in depth and cannot be reached through the files today: the department files'
     * reading ({@code ConfigFileReader}) already refuses a missing antibiotic list ({@code antibiotics()}) and, in every
     * form version, any antibiotic on a panel, an exclusion or the urine-only list that is not a row of the current
     * antibiotic list ({@code ANTIBIOTIC_UNKNOWN}), before this load starts. It stays in case that reading changes.
     */
    private void checkFormsAgainstReleases(ConfigFiles files, List<IsolateTest> isolateTests) {
        if (isolateTests.isEmpty()) {
            return;
        }
        ReleaseFile organismRelease = currentRelease(files, ReferenceKind.ORGANISMS);
        ReleaseFile antibioticRelease = currentRelease(files, ReferenceKind.ANTIBIOTICS);
        Set<String> organismCodes = organismRelease.lists().get(ReferenceFields.TargetList.ORGANISM);
        Set<String> antibioticCodes = antibioticRelease.lists().get(ReferenceFields.TargetList.ANTIBIOTIC);
        for (IsolateTest isolateTest : isolateTests) {
            Map<Integer, UUID> stored = new TreeMap<>();
            schemas.findByTestDefinitionIdOrderByVersionAsc(isolateTest.test().getId())
                    .forEach(schema -> stored.put(schema.getVersion(), schema.getId()));
            for (FormVersion version : isolateTest.file().versions().values()) {
                Vocabulary vocabulary = IsolateVocabularyParser.parse(
                        Objects.requireNonNull(stored.get(version.version()), "stored form version"),
                        version.version(),
                        version.schema(),
                        isolateTest.file().isolatesField());
                for (IsolateVocabularies.Organism organism : vocabulary.organisms()) {
                    if (!organismCodes.contains(organism.code())) {
                        throw new ConfigLoadException(formOrganismMissing(
                                isolateTest.department(),
                                isolateTest.file().code(),
                                version.version(),
                                organism.code(),
                                organismRelease.number()));
                    }
                }
                for (IsolateVocabularies.Panel panel :
                        vocabulary.antibioticPanels().panels()) {
                    for (String antibiotic : panel.antibiotics()) {
                        if (!antibioticCodes.contains(antibiotic)) {
                            throw new ConfigLoadException(formAntibioticMissing(
                                    isolateTest.department(),
                                    isolateTest.file().code(),
                                    version.version(),
                                    antibiotic,
                                    antibioticRelease.number()));
                        }
                    }
                }
            }
        }
    }

    /**
     * Stage 6, step M6.9e (M6-Q11, answered by decision D336 (1), option (B); register item 141; Erratum 3 to 5e, E44,
     * E66 and E67), after {@link #checkFormsAgainstReleases}: the organism check over every stored form version that
     * the check before it did not cover. It reads the form versions of every stored test, in any department, through
     * this module's repositories (no native SQL), and takes each one whose stored schema holds an isolates group by
     * its shape alone ({@link #isolateGroups}) and whose test is not among {@code isolateTests} (the tests of the files
     * with an isolates field, every stored version of which the check before it walked). So a test dropped from its
     * department's file and a test whose file lost its isolates field are found by the same selection. Every code of
     * each such group's organism enum must be in the current organism release, or the start is refused with
     * {@link #formOrganismMissing}, naming the department, the test and the version from the stored rows. A stored
     * schema with no such group is not read further, so no other department's start is stopped for an unrelated reason
     * (the reason D336 (1) gives against refusing every stored test missing from its file). Only the organism half: it
     * guards the organism key that stays not validated (Erratum 3 to 5e, E43); the antibiotic half stays where it is.
     * The order is fixed (departments, then tests by code, then versions), so a refusal names the same version on every
     * run.
     */
    private void checkStoredIsolateForms(ConfigFiles files, List<IsolateTest> isolateTests) {
        Set<UUID> walked = new HashSet<>();
        isolateTests.forEach(isolateTest -> walked.add(isolateTest.test().getId()));
        List<Department> stored = new ArrayList<>(departments.findAll());
        stored.sort(Comparator.comparing(Department::getCode));
        ReleaseFile organismRelease = null;
        for (Department department : stored) {
            Map<UUID, String> testCodes = new HashMap<>();
            tests.findByDepartmentIdOrderByCode(department.getId())
                    .forEach(test -> testCodes.put(test.getId(), test.getCode()));
            List<FormSchema> versions = new ArrayList<>(schemas.findByDepartmentId(department.getId()));
            versions.sort(Comparator.comparing(
                            (FormSchema version) -> testCodes.getOrDefault(version.getTestDefinitionId(), ""))
                    .thenComparingInt(FormSchema::getVersion));
            for (FormSchema version : versions) {
                if (walked.contains(version.getTestDefinitionId())) {
                    continue;
                }
                for (JsonNode organisms : isolateGroups(version.getSchema())) {
                    if (organismRelease == null) {
                        // Only a stored isolates group needs the organism list, so a tree without one is refused
                        // here only when such a group exists (the same message as the check before this one).
                        organismRelease = currentRelease(files, ReferenceKind.ORGANISMS);
                    }
                    Set<String> listed = organismRelease.lists().get(ReferenceFields.TargetList.ORGANISM);
                    for (int position = 0; position < organisms.size(); position++) {
                        JsonNode code = organisms.get(position);
                        if (!code.isString() || !listed.contains(code.asString())) {
                            throw new ConfigLoadException(formOrganismMissing(
                                    department.getCode(),
                                    Objects.requireNonNull(
                                            testCodes.get(version.getTestDefinitionId()), "stored test of the version"),
                                    version.getVersion(),
                                    namedCode(code, position),
                                    organismRelease.number()));
                        }
                    }
                }
            }
        }
    }

    /**
     * The organism enums of {@code schema}'s isolates groups, found by shape alone (step M6.9e): each top-level
     * property that is an array whose {@code items} are an object whose properties are exactly the fields
     * {@code ConfigFileReader.checkIsolates} requires of an isolate ({@link ConfigFileReader#ISOLATE_FIELDS}), with
     * {@link ConfigFileReader#SUSCEPTIBILITY} allowed beside them, and whose {@code organism} has an enum array.
     * The organism enum is read directly, not through {@link IsolateVocabularyParser}, which needs every hint of a
     * checked form and throws without them: the walk asks only which codes a stored version lists.
     */
    private static List<JsonNode> isolateGroups(JsonNode schema) {
        List<JsonNode> groups = new ArrayList<>();
        for (Map.Entry<String, JsonNode> property : schema.path("properties").properties()) {
            JsonNode field = property.getValue();
            JsonNode items = field.path("items");
            JsonNode entry = items.path("properties");
            if (!field.path("type").asString("").equals("array")
                    || !items.path("type").asString("").equals("object")
                    || !entry.isObject()) {
                continue;
            }
            Set<String> names = new HashSet<>(entry.propertyNames());
            names.remove(ConfigFileReader.SUSCEPTIBILITY);
            JsonNode organisms = entry.path("organism").path("enum");
            if (names.equals(ConfigFileReader.ISOLATE_FIELDS) && organisms.isArray()) {
                groups.add(organisms);
            }
        }
        return groups;
    }

    /**
     * The code a refusal of {@link #checkStoredIsolateForms} names: the stored value when it has the format of a
     * platform code ({@link ReferenceReleaseReader#CODE}); otherwise only its position in the enum, counted from 0
     * (E160), so a stored value that is not a code (possible only by a hand edit of {@code form_schema}) is
     * never echoed.
     */
    private static String namedCode(JsonNode code, int position) {
        if (code.isString()
                && ReferenceReleaseReader.CODE.matcher(code.asString()).matches()) {
            return code.asString();
        }
        return "at position " + position;
    }

    /** The current (highest) release of {@code kind}, which the form check needs. */
    private static ReleaseFile currentRelease(ConfigFiles files, ReferenceKind kind) {
        List<ReleaseFile> releases = files.releases(kind);
        if (releases.isEmpty()) {
            throw new ConfigLoadException(noRelease(kind));
        }
        return releases.getLast();
    }

    /**
     * A form version holds isolates but {@code kind}'s list has no release (M6.5). Reachable for organisms (a tree
     * without {@code reference/organisms.json}); for antibiotics the files' reading refuses first (see
     * {@link #checkFormsAgainstReleases}).
     */
    static String noRelease(ReferenceKind kind) {
        return "A published form version holds isolates, but the " + kind.fileStem() + " list has no release: "
                + ReferenceReleaseReader.currentFile(kind) + " is missing.";
    }

    /** A published form version lists an organism the current organism release does not hold (M6.5). */
    static String formOrganismMissing(String department, String test, int version, String code, int release) {
        return "Form version " + version + " of department " + department + ", test " + test + ", lists organism "
                + code + ", which is not in release " + release + " of organisms, the current organism list. Every"
                + " organism of a published form version needs its code in the organism list: add it in a new"
                + " release.";
    }

    /** A published form version has, on a panel, an antibiotic the current antibiotic release does not hold (M6.5). */
    static String formAntibioticMissing(String department, String test, int version, String code, int release) {
        return "Form version " + version + " of department " + department + ", test " + test + ", has antibiotic "
                + code + " on a panel, which is not in release " + release + " of antibiotics, the current antibiotic"
                + " list. Every antibiotic of a published form version needs its code in the antibiotic list: add it"
                + " in a new release.";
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
