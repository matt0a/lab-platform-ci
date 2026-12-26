package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Column;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ColumnType;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.FileKind;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection;
import gy.gov.moh.nphrl.labplatform.config.ImportProjection.Field;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads and checks the import profiles, {@code imports/<department>/<test>.v<n>.json} under the configuration's
 * location (main-application plan 5c (a), S5.4), against the department files and forms already read
 * ({@link ConfigFiles}). Runs at start, before anything is written; a file that breaks a rule stops the start with a
 * fixed message naming the file and the rule (never a column of a data file: there is none here).
 *
 * <p><b>The rules</b> (one constant per rule, each with a bad file in {@code ImportProfilesTest}):
 *
 * <ol>
 *   <li>The file is {@code imports/<department>/<test>.v<n>.json}, and its {@code department}, {@code test} and
 *       {@code version} say the same ({@link #FILE_NAME}).
 *   <li>It is a JSON object with exactly the keys {@code x-illustrative} (optional), {@code department}, {@code test},
 *       {@code version}, {@code formVersion}, {@code fileKind} and {@code columns}; each column exactly
 *       {@code header}, {@code type} and {@code required} ({@link #SHAPE}).
 *   <li>{@code fileKind} is {@code CSV} ({@link #FILE_KIND}).
 *   <li>The department and its test are configured ({@link #UNKNOWN_TEST}).
 *   <li>The test is not retired ({@link #RETIRED_TEST}).
 *   <li>The test's form is importable ({@link #NOT_IMPORTABLE}), and its importable projection names no field
 *       {@code accession_no} or {@code released_at}, the reader's own columns ({@link #RESERVED_FIELD}; E109).
 *   <li>{@code formVersion} is a version of the test's form on disk, and the test's newest profile is made from the
 *       test's current form version ({@link #FORM_VERSION}, {@link #NOT_CURRENT}).
 *   <li>The columns are exactly {@code accession_no}, then {@code <test>.<field>} for each field of that form version's
 *       importable projection, in the form's order, with the field's type and required flag, then
 *       {@code <test>.released_at}, a required date-time ({@link #RELEASED_AT}, {@link #COLUMNS}).
 * </ol>
 */
final class ImportProfileReader {

    static final String FOLDER = "imports";

    static final String RELEASED_AT =
            "An import profile's last column must be <test>.released_at, a required DATE_TIME:"
                    + " every loaded result carries the time it was authorised: ";

    static final String COLUMNS = "An import profile's columns must be accession_no, then <test>.<field> for each field"
            + " of its form version's importable projection, in the form's order and with the field's type and required"
            + " flag, then <test>.released_at: ";

    static final String FILE_NAME =
            "An import profile must be imports/<department>/<test>.v<n>.json and name the same department, test and"
                    + " version: ";

    static final String SHAPE = "An import profile must hold exactly department, test, version, formVersion, fileKind"
            + " and columns (and an optional x-illustrative note), each column exactly header, type and required: ";

    static final String FILE_KIND = "An import profile's fileKind must be CSV: ";

    static final String UNKNOWN_TEST = "An import profile names a department or test that is not configured: ";

    static final String RETIRED_TEST = "An import profile names a retired test (a retired test is never loaded): ";

    static final String NOT_IMPORTABLE =
            "An import profile names a test whose form is not importable (an isolates field,"
                    + " or a required field outside the importable projection): ";

    static final String FORM_VERSION = "An import profile's formVersion must be a version of its test's form: ";

    static final String NOT_CURRENT = "A test's newest import profile must be made from its current form version (a new"
            + " form version needs a new profile version): ";

    static final String ACCESSION_NO = "accession_no";

    static final String RELEASED_AT_FIELD = "released_at";

    /**
     * Erratum 4, E109 (S5.10h): a form whose importable projection holds a field with one of the two names the reader
     * keeps for a file's own columns ({@link #ACCESSION_NO}, {@link #RELEASED_AT_FIELD}). Followed by the form and the
     * field's name only.
     */
    static final String RESERVED_FIELD =
            "An import profile's form has a field whose name the reader keeps for a file's own column: ";

    private static final Set<String> RESERVED_FIELD_NAMES = Set.of(ACCESSION_NO, RELEASED_AT_FIELD);

    private static final Pattern NAME = Pattern.compile("^([a-z][a-z0-9]*(?:[_-][a-z0-9]+)*)\\.v([1-9][0-9]*)\\.json$");

    private static final Set<String> KEYS =
            Set.of("x-illustrative", "department", "test", "version", "formVersion", "fileKind", "columns");

    private static final Set<String> REQUIRED_KEYS =
            Set.of("department", "test", "version", "formVersion", "fileKind", "columns");

    private static final Set<String> COLUMN_KEYS = Set.of("header", "type", "required");

    /** Duplicate keys fail, as in the department files. */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private final ResourcePatternResolver resolver;
    private final String location;

    /** @param location the configuration's base location, as {@link ConfigFileReader} takes it */
    ImportProfileReader(ResourcePatternResolver resolver, String location) {
        this.resolver = resolver;
        this.location = location.endsWith("/") ? location : location + "/";
    }

    /** The checked profiles of every file, ordered by department, test and version; none if there is no folder. */
    List<ProfileFile> read(ConfigFiles config) {
        if (resources(FOLDER + "/*.json").length > 0) {
            throw new ConfigLoadException(FILE_NAME + FOLDER + "/*.json.");
        }
        List<ProfileFile> profiles = new ArrayList<>();
        Resource[] files = resources(FOLDER + "/*/*.json");
        Arrays.sort(files, Comparator.comparing(ImportProfileReader::relativePath));
        for (Resource file : files) {
            profiles.add(profile(file, config));
        }
        checkNewestAreCurrent(profiles, config);
        profiles.sort(Comparator.comparing(ProfileFile::departmentCode)
                .thenComparing(ProfileFile::testCode)
                .thenComparingInt(ProfileFile::version));
        return List.copyOf(profiles);
    }

    private ProfileFile profile(Resource file, ConfigFiles config) {
        String path = relativePath(file);
        String folder = parentName(file);
        Matcher name = NAME.matcher(Objects.requireNonNullElse(file.getFilename(), ""));
        if (!name.matches()) {
            throw new ConfigLoadException(FILE_NAME + path + ".");
        }
        JsonNode root = readObject(file, path);
        if (!KEYS.containsAll(root.propertyNames())
                || !root.propertyNames().containsAll(REQUIRED_KEYS)
                || !root.get("department").isString()
                || !root.get("test").isString()
                || !root.get("version").isInt()
                || !root.get("formVersion").isInt()
                || !root.get("fileKind").isString()
                || !root.get("columns").isArray()) {
            throw new ConfigLoadException(SHAPE + path + ".");
        }
        String department = root.get("department").asString();
        String test = root.get("test").asString();
        int version = root.get("version").asInt();
        if (!department.equals(folder) || !test.equals(name.group(1)) || version != Integer.parseInt(name.group(2))) {
            throw new ConfigLoadException(FILE_NAME + path + ".");
        }
        List<FileColumn> columns = new ArrayList<>();
        for (JsonNode column : root.get("columns")) {
            if (!column.isObject()
                    || !Set.copyOf(column.propertyNames()).equals(COLUMN_KEYS)
                    || !column.get("header").isString()
                    || !column.get("type").isString()
                    || !column.get("required").isBoolean()) {
                throw new ConfigLoadException(SHAPE + path + ".");
            }
            columns.add(new FileColumn(
                    column.get("header").asString(),
                    column.get("type").asString(),
                    column.get("required").asBoolean()));
        }
        if (!root.get("fileKind").asString().equals(FileKind.CSV.name())) {
            throw new ConfigLoadException(FILE_KIND + path + ".");
        }
        TestFile testFile = config.department(department)
                .flatMap(departmentFile -> departmentFile.test(test))
                .orElseThrow(() -> new ConfigLoadException(UNKNOWN_TEST + path + "."));
        if (testFile.retired()) {
            throw new ConfigLoadException(RETIRED_TEST + path + ".");
        }
        int formVersion = root.get("formVersion").asInt();
        FormVersion form = testFile.versions().get(formVersion);
        if (form == null) {
            throw new ConfigLoadException(FORM_VERSION + path + ".");
        }
        ImportProjection projection = ImportProjections.of(form.schema(), testFile.isolatesField());
        if (!projection.importable()) {
            throw new ConfigLoadException(NOT_IMPORTABLE + path + ".");
        }
        // Erratum 4, E109 (S5.10h): the two names the reader keeps for a file's own columns (E96: the stored values
        // never
        // hold the accession number). The message names the form and the field's name, nothing else.
        for (Field field : projection.fields()) {
            if (RESERVED_FIELD_NAMES.contains(field.name())) {
                throw new ConfigLoadException(RESERVED_FIELD + "forms/" + department + "/" + test + ".v" + formVersion
                        + ", field " + field.name() + ".");
            }
        }
        return new ProfileFile(
                department, test, version, formVersion, FileKind.CSV, checkedColumns(test, projection, columns, path));
    }

    /** The file's columns, checked against the projection, with each field's enum and pattern from the form. */
    private static List<Column> checkedColumns(
            String test, ImportProjection projection, List<FileColumn> columns, String path) {
        FileColumn last = columns.isEmpty() ? null : columns.getLast();
        if (last == null
                || !last.header().equals(test + "." + RELEASED_AT_FIELD)
                || !last.type().equals(ColumnType.DATE_TIME.name())
                || !last.required()) {
            throw new ConfigLoadException(RELEASED_AT + path + ".");
        }
        List<Column> expected = expectedColumns(test, projection);
        List<FileColumn> expectedAsWritten = expected.stream()
                .map(column -> new FileColumn(column.header(), column.type().name(), column.required()))
                .toList();
        if (!columns.equals(expectedAsWritten)) {
            throw new ConfigLoadException(COLUMNS + path + ".");
        }
        return expected;
    }

    /** The columns a profile of {@code test} made from {@code projection} must have (plan 5c (a)). */
    static List<Column> expectedColumns(String test, ImportProjection projection) {
        List<Column> columns = new ArrayList<>();
        columns.add(Column.of(ACCESSION_NO, ACCESSION_NO, ColumnType.ACCESSION_NO, true));
        for (Field field : projection.fields()) {
            columns.add(new Column(
                    test + "." + field.name(),
                    field.name(),
                    ColumnType.valueOf(field.kind().name()),
                    field.required(),
                    field.enumCodes(),
                    field.enumLabels(),
                    field.pattern(),
                    field.integer()));
        }
        columns.add(Column.of(test + "." + RELEASED_AT_FIELD, RELEASED_AT_FIELD, ColumnType.DATE_TIME, true));
        return columns;
    }

    /** Rule 7, second half: the newest profile of each test is made from the test's current form version. */
    private static void checkNewestAreCurrent(List<ProfileFile> profiles, ConfigFiles config) {
        Map<String, ProfileFile> newest = new HashMap<>();
        for (ProfileFile profile : profiles) {
            newest.merge(
                    profile.departmentCode() + "/" + profile.testCode(),
                    profile,
                    (a, b) -> a.version() >= b.version() ? a : b);
        }
        for (ProfileFile profile : newest.values()) {
            int current = config.department(profile.departmentCode())
                    .flatMap(department -> department.test(profile.testCode()))
                    .map(TestFile::currentVersion)
                    .orElseThrow();
            if (profile.formVersion() != current) {
                throw new ConfigLoadException(NOT_CURRENT + FOLDER + "/" + profile.departmentCode() + "/"
                        + profile.testCode() + ".v" + profile.version() + ".json.");
            }
        }
    }

    private Resource[] resources(String pattern) {
        try {
            return resolver.getResources(location + pattern);
        } catch (IOException e) {
            throw new ConfigLoadException("Configuration files could not be listed: " + pattern + ".", e);
        }
    }

    private static JsonNode readObject(Resource file, String path) {
        JsonNode node;
        try (InputStream in = file.getInputStream()) {
            node = JSON.readTree(in);
        } catch (IOException | JacksonException e) {
            throw new ConfigLoadException("Configuration file is not readable JSON: " + path + ".", e);
        }
        if (node == null || !node.isObject()) {
            throw new ConfigLoadException(SHAPE + path + ".");
        }
        return node;
    }

    /** {@code imports/<folder>/<file>}: the last two segments of the resource's location under the folder. */
    private static String relativePath(Resource file) {
        return FOLDER + "/" + parentName(file) + "/" + file.getFilename();
    }

    private static String parentName(Resource file) {
        try {
            String url = file.getURL().toString();
            String withoutName = url.substring(0, url.lastIndexOf('/'));
            return withoutName.substring(withoutName.lastIndexOf('/') + 1);
        } catch (IOException e) {
            throw new ConfigLoadException("Configuration files could not be listed: " + FOLDER + ".", e);
        }
    }

    /** A column as written in the file. */
    private record FileColumn(String header, String type, boolean required) {}

    /** One checked profile file, before its department and test ids are resolved. */
    record ProfileFile(
            String departmentCode,
            String testCode,
            int version,
            int formVersion,
            FileKind fileKind,
            List<Column> columns) {

        ProfileFile {
            columns = List.copyOf(columns);
        }
    }
}
