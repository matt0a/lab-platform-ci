package gy.gov.moh.nphrl.labplatform.config.internal;

import com.networknt.schema.Schema;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Chart;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Kpi;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.AntibioticFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.AntibioticListFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FacilityFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.FormVersion;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.KitControlFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.LimitControlFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.QcLevelFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.QcTestFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.TestFile;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reads and validates the department configuration files under a base location (plan §2.7, department-config
 * skill), without touching the database:
 *
 * <pre>
 * departments/&lt;dept&gt;.json
 * forms/&lt;dept&gt;/&lt;test&gt;.v&lt;N&gt;.schema.json   (JSON Schema draft 2020-12, strict dialect)
 * forms/&lt;dept&gt;/&lt;test&gt;.v&lt;N&gt;.ui.json       (UI layout)
 * facilities.json                            (the facility list, S3b.2)
 * antibiotics.json                           (the antibiotic reference list, S3b.13)
 * </pre>
 *
 * <p>Every version file on disk is read (published versions stay for the results entered on them); the version the
 * department file references is the current one and must be the highest, so adding {@code v<N+1>} means
 * referencing it in the same change. Each version is checked: strict dialect (unknown keywords fail), {@code $id},
 * UI layout listing every field exactly once, and for the current version the typed-column mapping
 * ({@code valueField}, {@code interpretationField}, units and decimals for numeric tests; the
 * {@code isolatesField} of S3b.4). Any problem throws
 * {@link ConfigLoadException} with a fixed message naming the file or the department, test and version.
 */
final class ConfigFileReader {

    /** {@code department.code} / {@code test_definition.code} CHECK constraints (V2). */
    static final Pattern CODE = Pattern.compile("^[a-z][a-z0-9]*([_-][a-z0-9]+)*$");

    private static final int MAX_CODE_LENGTH = 64;

    private static final Set<String> QC_KEYS = Set.of("tests");
    private static final Set<String> NUMERIC_QC_ENTRY_KEYS = Set.of("test", "levels", "rules", "frequency");
    private static final Set<String> KIT_QC_ENTRY_KEYS = Set.of("test", "kitControls");
    private static final Set<String> QC_LEVEL_KEYS = Set.of("level", "lot", "mean", "sd", "unit");
    private static final Set<String> KIT_CONTROL_KEYS = Set.of("name", "expected");
    private static final Set<String> LIMIT_QC_ENTRY_KEYS = Set.of("test", "limitControls");
    private static final Set<String> LIMIT_CONTROL_KEYS = Set.of("level", "name", "lot", "below", "above");

    private static final Set<String> DASHBOARD_KEYS = Set.of("kpis", "charts");

    /** The facility list (S3b.2). */
    static final String FACILITIES_FILE = "facilities.json";

    /**
     * The facility file's keys. {@code x-release} is its release header (stage 6, M6.3), read and required by
     * {@link ReferenceReleaseReader}.
     */
    private static final Set<String> FACILITIES_KEYS =
            Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "facilities");

    private static final Set<String> FACILITY_KEYS = Set.of("code", "name", "region", "active");

    /** {@code facility_code_format_check} (V27). */
    static final Pattern FACILITY_CODE = Pattern.compile("^[A-Z0-9][A-Z0-9_-]{0,31}$");

    /** {@code facility_name_check} (V27). */
    private static final int MAX_FACILITY_NAME_LENGTH = 200;

    /** The antibiotic reference list (S3b.13). */
    static final String ANTIBIOTICS_FILE = "antibiotics.json";

    /**
     * The antibiotic file's keys. {@code x-release} is its release header (stage 6, M6.2), read and required by
     * {@link ReferenceReleaseReader}.
     */
    private static final Set<String> ANTIBIOTICS_KEYS =
            Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "aware", "antibiotics");

    private static final Set<String> ANTIBIOTIC_KEYS = Set.of("code", "name", "aware", "active");

    /** {@code antibiotic_code_format_check} (V32), the {@code result_isolate.organism_code} format (V29). */
    static final Pattern ANTIBIOTIC_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    /** {@code antibiotic_aware_group_check} (V32): the three WHO AWaRe groups. */
    static final Set<String> AWARE_GROUPS = Set.of("ACCESS", "WATCH", "RESERVE");

    /** {@code antibiotic_name_check} (V32). */
    private static final int MAX_ANTIBIOTIC_NAME_LENGTH = 200;

    private static final Set<String> KPI_KEYS = Set.of("metric", "label", "test", "compare", "ci", "specimen");
    private static final Set<String> CHART_KEYS = Set.of("type", "metric", "title", "test", "groupBy", "ci");

    static final String AMR_CHART = "A dashboard chart names an AMR metric; AMR metrics are KPIs only (charts read"
            + " GET /api/v1/metrics/amr.*): ";

    static final String AMR_MIXED =
            "A dashboard holds AMR KPIs and other entries; an AMR dashboard holds AMR KPIs" + " only: ";

    static final String AMR_TEST = "An AMR KPI names a test; AMR figures cover every culture test of the department: ";

    static final String AMR_WITHOUT_ISOLATES =
            "A dashboard names an AMR metric, but no test of the department file" + " maps an isolatesField: ";

    static final String SPECIMEN_UNSUPPORTED =
            "A dashboard KPI names a specimen group, which only amr.cultures and" + " amr.positivity take: ";

    static final String SPECIMEN_UNKNOWN = "A dashboard KPI specimen must be BLOOD, URINE or OTHER: ";

    static final String COMPARE_UNSUPPORTED =
            "A dashboard KPI compares a metric that has no previous-period comparison (results.* only): ";

    static final String GROUPING_UNSUPPORTED = "A dashboard chart groups a metric in a way it does not support"
            + " (QC metrics by day, week or test; qc.precision not at all): ";

    /** S2.15: a retired test is kept for its stored results only, so no current figure may name it. */
    static final String DASHBOARD_RETIRED_TEST = "A dashboard entry names a retired test (retired tests are kept for"
            + " their stored results only, never shown as current figures): ";

    /** S2.15: a retired test gets no new QC runs, so no QC entry may name it. */
    static final String QC_RETIRED_TEST =
            "A QC entry names a retired test (retired tests get no new QC runs or lots): ";

    /** The Westgard rule codes of the lab-qc-statistics skill ({@code qc_measurement_violations_check}, V5). */
    private static final Set<String> WESTGARD_RULES = Set.of("1-2s", "1-3s", "2-2s", "R-4s", "4-1s", "10x");

    /** Most isolates per culture ({@code result_isolate_position_check}, V29). */
    static final int MAX_ISOLATES = 3;

    /** {@code result_isolate_phenotypes_check} (V29): the resistance phenotypes of the Stage 3b definitions. */
    static final Set<String> ISOLATE_PHENOTYPES = Set.of("ESBL", "CRE", "MBL", "MRSA", "VRE", "ICR");

    /**
     * The fields every isolate has (S3b.4). Package-visible since step M6.9e: {@code ConfigLoader}'s walk over the
     * stored form versions selects an isolates group by this same shape.
     */
    static final Set<String> ISOLATE_FIELDS = Set.of("organism", "screen_complete", "phenotypes");

    /** The optional field of an isolate (S3b.13): its per-antibiotic results, S, I or R. */
    static final String SUSCEPTIBILITY = "susceptibility";

    /** The letters a susceptibility result may hold (S3b.13; the V33 CHECK on the stored results). */
    static final Set<String> INTERPRETATIONS = Set.of("S", "I", "R");

    private static final Set<String> PANEL_KEYS = Set.of("group", "label", "antibiotics");
    private static final Set<String> RUN_KEYS = Set.of("text", "italic");

    // ---- susceptibility results (S3b.13 U1b): fixed messages, each stops startup ----

    static final String SUSCEPTIBILITY_SHAPE = "An isolate's susceptibility results need one property per antibiotic,"
            + " each with a title and exactly the values S, I and R, and the hints x-panels and x-breakpoints: ";

    static final String PANEL_SHAPE = "Every x-panels entry needs exactly group (an organism group of the form, listed"
            + " once), label (a list of runs, each with exactly text and italic, whose joined text is not blank) and"
            + " antibiotics (codes, each listed once): ";

    static final String ANTIBIOTIC_UNKNOWN =
            "An antibiotic code of the susceptibility results is not in " + ANTIBIOTICS_FILE;

    static final String ANTIBIOTIC_TITLE =
            "In the current form version, a susceptibility result's title must equal its antibiotic's name in "
                    + ANTIBIOTICS_FILE;

    static final String ANTIBIOTIC_INACTIVE =
            "The current form version uses an antibiotic that is inactive in " + ANTIBIOTICS_FILE;

    static final String PANEL_PROPERTIES =
            "The susceptibility results must list exactly the antibiotics on the panels: ";

    static final String PANEL_EXCLUSIONS = "Every x-panel-exclusions entry must name an organism whose group has a"
            + " panel and list codes from that panel, each once: ";

    static final String URINE_ONLY = "Every x-urine-only code must be on a panel and listed once: ";

    static final String SUSCEPTIBILITY_RULES =
            "The form's susceptibility rules disagree with its x-panels and x-panel-exclusions hints";

    /** {@code qc_lot.expected_value} CHECK constraint (V5), also {@code result_isolate.organism_code} (V29). */
    private static final Pattern EXPECTED_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private static final Pattern FORM_REF = Pattern.compile("^forms/([a-z0-9_-]+)/([a-z0-9_-]+)\\.v([1-9][0-9]*)$");

    private static final Set<String> WIDGETS = Set.of("number", "text", "textarea", "select", "radio", "date");

    private static final Set<String> UI_KEYS = Set.of("version", "layout", "widgets", "x-illustrative");

    static final String QC_WITHOUT_PLAUSIBLE_RANGE = "A numeric test with QC needs a minimum and a maximum on its"
            + " value field in its current form version (the plausible range QC entry checks): ";

    // ---- limit controls (S3.13 U4a, D107): fixed messages, each stops startup ----

    static final String LIMIT_ON_NUMERIC_TEST =
            "Limit controls are for a qualitative test; a numeric test has control levels: ";

    static final String LIMIT_WITHOUT_VALUE_FIELD = "Limit controls need the test's value field to be a number with"
            + " x-unit, x-decimals, a minimum and a maximum in its current form version: ";

    static final String LIMIT_ENTRY_SHAPE =
            "A QC entry with limit controls has only the keys test and limitControls, with at least one control: ";

    static final String LIMIT_CONTROL_UNKNOWN_KEY =
            "A limit control has only the keys level, name, lot and one of below or above: ";

    static final String LIMIT_CONTROL_INVALID = "A limit control needs a level from 1 to 9, a name and a lot number: ";

    static final String LIMIT_SIDE = "A limit control needs exactly one of below or above, as a number: ";

    static final String LIMIT_DUPLICATE = "Limit control levels and names must be unique: ";

    static final String LIMIT_OUTSIDE_PLAUSIBLE_RANGE =
            "A limit control's limit must lie strictly inside the value field's minimum and maximum: ";

    static final String LIMIT_TOO_MANY_DECIMALS =
            "A limit control's limit has more decimals than the value field's x-decimals: ";

    static final String QC_TARGETS_OUTSIDE_PLAUSIBLE_RANGE = "A QC control level's target mean ± "
            + QcConfigDirectory.PLAUSIBLE_RANGE_MARGIN_SD + " SD must lie within the test's plausible range (the"
            + " minimum and maximum of its value field), so the range never refuses a real QC failure: ";

    static final String RANGES_INCONSISTENT = "The value field's ranges are inconsistent (they must satisfy critical"
            + " low < reference low <= reference high < critical high, all within minimum and maximum): ";

    /** The refusal of a number outside the bounds; the file and the node's JSON Pointer follow, never the number. */
    static final String NUMBER_OUT_OF_BOUNDS = "A number in a configuration file is too large, too small or has too"
            + " many digits (at most 30 digits before the point and 50 after it)";

    /**
     * Duplicate keys fail; numbers are read exactly (floats as {@link BigDecimal}, integers exact by default) and
     * kept as written (no trailing zeros stripped), so the checksum compares values, never double roundings.
     */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .disable(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES)
            .build();

    private final ResourcePatternResolver resolver;
    private final String location;

    /**
     * @param location base location ending in {@code /}, e.g. {@code classpath:config/} or {@code file:/srv/config/}
     */
    ConfigFileReader(ResourcePatternResolver resolver, String location) {
        this.resolver = resolver;
        this.location = location.endsWith("/") ? location : location + "/";
    }

    ConfigFiles read() {
        Resource[] files = resources("departments/*.json");
        if (files.length == 0) {
            throw new ConfigLoadException("No department configuration files found (departments/*.json).");
        }
        // Main-application plan, stage 6, 5e (a) step 1 (M6.1): every release file of every kind read as releases, its
        // header, numbering and entries checked, before anything else is read or written.
        Map<ReferenceKind, List<ReleaseFile>> releases = new ReferenceReleaseReader(resolver, location).read();
        AntibioticListFile antibiotics = antibiotics();
        List<DepartmentFile> departments = new ArrayList<>();
        Arrays.stream(files)
                .sorted(Comparator.comparing(Resource::getFilename))
                .forEach(file -> departments.add(department(file, antibiotics)));
        List<FacilityFile> facilities = facilities();
        if (departments.stream().anyMatch(DepartmentFile::facilityRequired)
                && facilities.stream().noneMatch(FacilityFile::active)) {
            throw new ConfigLoadException("A department requires a facility at registration, but " + FACILITIES_FILE
                    + " lists no active facility.");
        }
        return new ConfigFiles(departments, facilities, antibiotics, releases);
    }

    // ---- facility list ----

    /**
     * {@code facilities.json} (S3b.2): an object with a {@code facilities} array (and an optional
     * {@code x-illustrative} note). Each entry has exactly a code (upper case, {@link #FACILITY_CODE}), a name, a
     * region from 1 to 10 and an {@code active} JSON boolean. Fails closed: a missing file, an unknown or missing key,
     * a duplicate code or name, a bad region, or a code with the prefix reserved for the seed's made-up facilities
     * ({@link Facilities#SYNTHETIC_CODE_PREFIX}, D66) stops startup.
     */
    private List<FacilityFile> facilities() {
        Resource file = resolver.getResource(location + FACILITIES_FILE);
        if (!file.exists()) {
            throw new ConfigLoadException("The facility list is missing (" + FACILITIES_FILE + ").");
        }
        return facilityList(readObject(file, FACILITIES_FILE), FACILITIES_FILE);
    }

    /**
     * The entry parsing of a facility list, callable on any release file of the kind (main-application plan, stage 6,
     * M6.3: a history copy is read exactly as the current file), {@code path} naming the file in every message. The
     * rules are those of {@code facilities.json} (S3b.2), unchanged, the reserved {@code DEMO-} prefix included; the
     * release header is read by {@link ReferenceReleaseReader}.
     */
    static List<FacilityFile> facilityList(JsonNode root, String path) {
        if (!FACILITIES_KEYS.containsAll(root.propertyNames())
                || !root.path("facilities").isArray()) {
            throw new ConfigLoadException(
                    "The facility list must be an object with a \"facilities\" array only: " + path + ".");
        }
        JsonNode note = root.path("x-illustrative");
        if (!note.isMissingNode() && !note.isString()) {
            throw new ConfigLoadException("\"x-illustrative\" must be text: " + path + ".");
        }
        List<FacilityFile> facilities = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (JsonNode entry : root.path("facilities")) {
            FacilityFile facility = facility(entry, path);
            if (facility.code().startsWith(Facilities.SYNTHETIC_CODE_PREFIX)) {
                throw new ConfigLoadException("Facility codes starting with " + Facilities.SYNTHETIC_CODE_PREFIX
                        + " are reserved for the synthetic seed's made-up facilities: " + facility.code() + " in "
                        + path + ".");
            }
            if (!codes.add(facility.code())) {
                throw new ConfigLoadException("Facility code listed twice: " + facility.code() + " in " + path + ".");
            }
            if (!names.add(facility.name().strip().toLowerCase(Locale.ROOT))) {
                throw new ConfigLoadException("Facility name listed twice: " + facility.code() + " in " + path + ".");
            }
            facilities.add(facility);
        }
        return facilities;
    }

    private static FacilityFile facility(JsonNode entry, String path) {
        if (!entry.isObject() || !FACILITY_KEYS.equals(Set.copyOf(entry.propertyNames()))) {
            throw new ConfigLoadException(
                    "A facility needs exactly \"code\", \"name\", \"region\" and \"active\": " + path + ".");
        }
        JsonNode code = entry.path("code");
        if (!code.isString() || !FACILITY_CODE.matcher(code.asString()).matches()) {
            throw new ConfigLoadException(
                    "A facility code must be 1 to 32 capital letters, digits, - or _: " + path + ".");
        }
        String where = "facility " + code.asString() + " in " + path;
        JsonNode name = entry.path("name");
        // Not blank by the reference text scan's normalised copy (Erratum 2 to 5e, E42), so a name of only
        // no-break spaces or zero-width characters is no name; the message is unchanged.
        if (!name.isString()
                || ReferenceTextScan.normalise(name.asString()).isBlank()
                || name.asString().length() > MAX_FACILITY_NAME_LENGTH) {
            throw new ConfigLoadException(
                    "A facility needs a name of at most " + MAX_FACILITY_NAME_LENGTH + " characters: " + where + ".");
        }
        JsonNode region = entry.path("region");
        if (!region.isIntegralNumber()
                || !region.canConvertToInt()
                || region.intValue() < 1
                || region.intValue() > 10) {
            throw new ConfigLoadException("A facility region must be a whole number from 1 to 10: " + where + ".");
        }
        JsonNode active = entry.path("active");
        if (!active.isBoolean()) {
            throw new ConfigLoadException("A facility needs \"active\": true or false: " + where + ".");
        }
        return new FacilityFile(code.asString(), name.asString(), region.intValue(), active.booleanValue());
    }

    // ---- antibiotic reference list (S3b.13) ----

    /**
     * {@code antibiotics.json} (S3b.13): an object with the WHO AWaRe edition ({@code aware}, non-blank text), an
     * {@code antibiotics} array and an optional {@code x-illustrative} note. Each entry has exactly a code
     * ({@link #ANTIBIOTIC_CODE}), a name, an AWaRe group ({@link #AWARE_GROUPS}) and an {@code active} JSON boolean.
     * Fails closed: a missing file, an unknown or missing key, a bad code or group, or a duplicate code or name (names
     * compared without case or surrounding spaces) stops startup. The file order is the fixed reference order.
     */
    private AntibioticListFile antibiotics() {
        Resource file = resolver.getResource(location + ANTIBIOTICS_FILE);
        if (!file.exists()) {
            throw new ConfigLoadException("The antibiotic list is missing (" + ANTIBIOTICS_FILE + ").");
        }
        return antibioticList(readObject(file, ANTIBIOTICS_FILE), ANTIBIOTICS_FILE);
    }

    /**
     * The entry parsing of an antibiotic list, callable on any release file of the kind (main-application plan, stage 6,
     * M6.2: a history copy is read exactly as the current file), {@code path} naming the file in every message. The
     * rules are those of {@code antibiotics.json} (S3b.13), unchanged; the release header is read by
     * {@link ReferenceReleaseReader}. The cross-file rules about today's forms are applied to the current file only,
     * by the department files' reading.
     */
    static AntibioticListFile antibioticList(JsonNode root, String path) {
        if (!ANTIBIOTICS_KEYS.containsAll(root.propertyNames())
                || !root.path("antibiotics").isArray()) {
            throw new ConfigLoadException("The antibiotic list must be an object with \"aware\" and an"
                    + " \"antibiotics\" array only: " + path + ".");
        }
        JsonNode note = root.path("x-illustrative");
        if (!note.isMissingNode() && !note.isString()) {
            throw new ConfigLoadException("\"x-illustrative\" must be text: " + path + ".");
        }
        JsonNode edition = root.path("aware");
        if (!edition.isString() || edition.asString().isBlank()) {
            throw new ConfigLoadException(
                    "The antibiotic list needs \"aware\", the WHO AWaRe edition as text: " + path + ".");
        }
        List<AntibioticFile> antibiotics = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (JsonNode entry : root.path("antibiotics")) {
            AntibioticFile antibiotic = antibiotic(entry, path);
            if (!codes.add(antibiotic.code())) {
                throw new ConfigLoadException(
                        "Antibiotic code listed twice: " + antibiotic.code() + " in " + path + ".");
            }
            if (!names.add(antibiotic.name().strip().toLowerCase(Locale.ROOT))) {
                throw new ConfigLoadException(
                        "Antibiotic name listed twice: " + antibiotic.code() + " in " + path + ".");
            }
            antibiotics.add(antibiotic);
        }
        return new AntibioticListFile(edition.asString(), antibiotics);
    }

    private static AntibioticFile antibiotic(JsonNode entry, String path) {
        if (!entry.isObject() || !ANTIBIOTIC_KEYS.equals(Set.copyOf(entry.propertyNames()))) {
            throw new ConfigLoadException(
                    "An antibiotic needs exactly \"code\", \"name\", \"aware\" and \"active\": " + path + ".");
        }
        JsonNode code = entry.path("code");
        if (!code.isString() || !ANTIBIOTIC_CODE.matcher(code.asString()).matches()) {
            throw new ConfigLoadException("An antibiotic code must be a capital letter followed by at most 31 capital"
                    + " letters, digits or _: " + path + ".");
        }
        String where = "antibiotic " + code.asString() + " in " + path;
        JsonNode name = entry.path("name");
        // Not blank by the reference text scan's normalised copy (Erratum 2 to 5e, E42); message unchanged.
        if (!name.isString()
                || ReferenceTextScan.normalise(name.asString()).isBlank()
                || name.asString().length() > MAX_ANTIBIOTIC_NAME_LENGTH) {
            throw new ConfigLoadException("An antibiotic needs a name of at most " + MAX_ANTIBIOTIC_NAME_LENGTH
                    + " characters: " + where + ".");
        }
        JsonNode aware = entry.path("aware");
        if (!aware.isString() || !AWARE_GROUPS.contains(aware.asString())) {
            throw new ConfigLoadException(
                    "An antibiotic's AWaRe group must be ACCESS, WATCH or RESERVE: " + where + ".");
        }
        JsonNode active = entry.path("active");
        if (!active.isBoolean()) {
            throw new ConfigLoadException("An antibiotic needs \"active\": true or false: " + where + ".");
        }
        return new AntibioticFile(code.asString(), name.asString(), aware.asString(), active.booleanValue());
    }

    // ---- department files ----

    private DepartmentFile department(Resource file, AntibioticListFile antibiotics) {
        String fileName = file.getFilename();
        String path = "departments/" + fileName;
        String fileCode = fileName.substring(0, fileName.length() - ".json".length());
        if (!isCode(fileCode)) {
            throw new ConfigLoadException("Department file name is not a valid code: " + path + ".");
        }
        JsonNode root = readObject(file, path);
        String code = requiredText(root, "code", path);
        if (!code.equals(fileCode)) {
            throw new ConfigLoadException("Department code does not match its file name: " + path + ".");
        }
        String name = requiredText(root, "name", path);
        Sensitivity sensitivity = switch (requiredText(root, "sensitivity", path)) {
            case "standard" -> Sensitivity.STANDARD;
            case "sensitive" -> Sensitivity.SENSITIVE;
            default ->
                throw new ConfigLoadException(
                        "Department sensitivity must be \"standard\" or \"sensitive\": " + path + ".");
        };
        boolean restricted = restricted(root, path);
        boolean sealed = sealed(root, restricted, path);
        boolean identifiedView = identifiedView(root, path);
        boolean hubPanel = optionalFlag(root, "hubPanel", true, path);
        boolean facilityRequired = optionalFlag(root, "facilityRequired", false, path);
        JsonNode tests = root.path("tests");
        if (!tests.isArray()) {
            throw new ConfigLoadException("Department file has no \"tests\" array: " + path + ".");
        }
        List<TestFile> testFiles = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        for (JsonNode entry : tests) {
            TestFile test = test(code, entry, path, antibiotics);
            if (!codes.add(test.code())) {
                throw new ConfigLoadException("Test listed twice: department " + code + ", test " + test.code() + ".");
            }
            testFiles.add(test);
        }
        return new DepartmentFile(
                code,
                name,
                sensitivity,
                restricted,
                sealed,
                identifiedView,
                hubPanel,
                facilityRequired,
                testFiles,
                qc(code, root, testFiles, path),
                dashboard(root, testFiles, path));
    }

    /**
     * The required {@code restricted} flag (S3b.1, D54): a JSON boolean. Missing, null or any other type stops startup,
     * so a department is never left unrestricted by a typo.
     */
    private static boolean restricted(JsonNode root, String path) {
        JsonNode restricted = root.get("restricted");
        if (restricted == null || !restricted.isBoolean()) {
            throw new ConfigLoadException(
                    "Department file needs \"restricted\": true or false (a JSON boolean): " + path + ".");
        }
        return restricted.booleanValue();
    }

    /**
     * The required {@code sealed} flag (main-application plan M3.6): a JSON boolean, as {@code restricted}. A sealed
     * department must also be restricted (the CHECK of migration add_department_sealed), so {@code true} without
     * {@code "restricted": true} stops startup with its own message rather than a database error.
     */
    private static boolean sealed(JsonNode root, boolean restricted, String path) {
        JsonNode sealed = root.get("sealed");
        if (sealed == null || !sealed.isBoolean()) {
            throw new ConfigLoadException(
                    "Department file needs \"sealed\": true or false (a JSON boolean): " + path + ".");
        }
        if (sealed.booleanValue() && !restricted) {
            throw new ConfigLoadException(
                    "A sealed department must also be restricted (\"restricted\": true): " + path + ".");
        }
        return sealed.booleanValue();
    }

    /**
     * The required {@code identifiedView} flag (main-application plan M3.8, D139): a JSON boolean, as {@code restricted}
     * and {@code sealed}. Missing, null or any other type stops startup, so the identified view is never switched on or
     * left in doubt by a typo.
     */
    private static boolean identifiedView(JsonNode root, String path) {
        JsonNode identifiedView = root.get("identifiedView");
        if (identifiedView == null || !identifiedView.isBoolean()) {
            throw new ConfigLoadException(
                    "Department file needs \"identifiedView\": true or false (a JSON boolean): " + path + ".");
        }
        return identifiedView.booleanValue();
    }

    /**
     * An optional flag of a department file (S3b.2: {@code hubPanel}, {@code facilityRequired}): absent means
     * {@code absent}; present, it must be a JSON boolean (anything else, null included, stops startup).
     */
    private static boolean optionalFlag(JsonNode root, String field, boolean absent, String path) {
        JsonNode flag = root.get(field);
        if (flag == null) {
            return absent;
        }
        if (!flag.isBoolean()) {
            throw new ConfigLoadException(
                    "Department file field \"" + field + "\" must be true or false (a JSON boolean): " + path + ".");
        }
        return flag.booleanValue();
    }

    // ---- dashboard section ----

    /**
     * The optional {@code dashboard} section (department-config skill, plan S2.5): KPIs and charts that each name a
     * metric of the analytics vocabulary ({@link DepartmentDashboards#METRICS}), never SQL. Fails closed: unknown
     * keys, an unknown metric (also the retired {@code qc.cv}), a test that is not in this file, a comparison other
     * than {@code previous}, an unknown grouping or chart type, a non-boolean {@code ci} or a blank label or title
     * stop startup, and so does an entry its metric cannot serve: a comparison of a metric without one, or a grouping
     * the metric does not support ({@link DepartmentDashboards#GROUPINGS} and {@link DepartmentDashboards#COMPARABLE},
     * the same definitions the analytics catalogue uses for requests).
     *
     * <p>AMR metrics (S3b.9a, {@link DepartmentDashboards#AMR_METRICS}) are KPIs only, with no test, no comparison and
     * optionally a {@code specimen} group ({@link DepartmentDashboards#SPECIMEN_METRICS} only); a dashboard with an AMR
     * KPI holds nothing else, and its department has a test that maps an {@code isolatesField}. Anything else stops
     * startup.
     */
    private static Dashboard dashboard(JsonNode root, List<TestFile> tests, String path) {
        JsonNode dashboard = root.path("dashboard");
        if (dashboard.isMissingNode()) {
            return Dashboard.EMPTY;
        }
        if (!dashboard.isObject() || !DASHBOARD_KEYS.containsAll(dashboard.propertyNames())) {
            throw new ConfigLoadException(
                    "The dashboard section must be an object with \"kpis\" and \"charts\" arrays only: " + path + ".");
        }
        Set<String> testCodes = new HashSet<>();
        Set<String> retired = new HashSet<>();
        tests.forEach(test -> {
            testCodes.add(test.code());
            if (test.retired()) {
                retired.add(test.code());
            }
        });
        List<Kpi> kpis = new ArrayList<>();
        for (JsonNode entry : dashboardEntries(dashboard, "kpis", path)) {
            if (!entry.isObject() || !KPI_KEYS.containsAll(entry.propertyNames())) {
                throw new ConfigLoadException("A dashboard KPI has an unknown key: " + path + ".");
            }
            String metric = metric(entry, path);
            Kpi kpi = new Kpi(
                    metric,
                    requiredText(entry, "label", path),
                    dashboardTest(entry, testCodes, retired, path),
                    compare(entry, path),
                    ci(entry, path),
                    specimen(entry, metric, path));
            if (kpi.comparePrevious() && !DepartmentDashboards.supportsComparison(kpi.metric())) {
                throw new ConfigLoadException(COMPARE_UNSUPPORTED + path + ".");
            }
            if (DepartmentDashboards.isAmr(kpi.metric()) && kpi.test() != null) {
                throw new ConfigLoadException(AMR_TEST + path + ".");
            }
            kpis.add(kpi);
        }
        List<Chart> charts = new ArrayList<>();
        for (JsonNode entry : dashboardEntries(dashboard, "charts", path)) {
            if (!entry.isObject() || !CHART_KEYS.containsAll(entry.propertyNames())) {
                throw new ConfigLoadException("A dashboard chart has an unknown key: " + path + ".");
            }
            JsonNode type = entry.path("type");
            if (!type.isString() || !DepartmentDashboards.CHART_TYPES.contains(type.asString())) {
                throw new ConfigLoadException("A dashboard chart type must be \"line\" or \"bar\": " + path + ".");
            }
            if (entry.path("metric").isString()
                    && DepartmentDashboards.isAmr(entry.path("metric").asString())) {
                throw new ConfigLoadException(AMR_CHART + path + ".");
            }
            JsonNode groupBy = entry.path("groupBy");
            if (!groupBy.isMissingNode()
                    && !(groupBy.isString() && DepartmentDashboards.GROUP_BY.contains(groupBy.asString()))) {
                throw new ConfigLoadException(
                        "A dashboard chart groupBy must be day, week, region or test: " + path + ".");
            }
            Chart chart = new Chart(
                    type.asString(),
                    metric(entry, path),
                    requiredText(entry, "title", path),
                    dashboardTest(entry, testCodes, retired, path),
                    groupBy.isMissingNode() ? null : groupBy.asString(),
                    ci(entry, path));
            if (chart.groupBy() != null && !DepartmentDashboards.supportsGrouping(chart.metric(), chart.groupBy())) {
                throw new ConfigLoadException(GROUPING_UNSUPPORTED + path + ".");
            }
            charts.add(chart);
        }
        Dashboard read = new Dashboard(kpis, charts);
        if (read.amr()) {
            if (!charts.isEmpty() || kpis.stream().anyMatch(kpi -> !DepartmentDashboards.isAmr(kpi.metric()))) {
                throw new ConfigLoadException(AMR_MIXED + path + ".");
            }
            if (tests.stream().noneMatch(test -> test.isolatesField() != null)) {
                throw new ConfigLoadException(AMR_WITHOUT_ISOLATES + path + ".");
            }
        }
        return read;
    }

    /**
     * The optional {@code specimen} of a KPI (S3b.9a): only on {@link DepartmentDashboards#SPECIMEN_METRICS}, and one
     * of {@link DepartmentDashboards#SPECIMENS}.
     */
    private static String specimen(JsonNode entry, String metric, String path) {
        JsonNode specimen = entry.path("specimen");
        if (specimen.isMissingNode()) {
            return null;
        }
        if (!DepartmentDashboards.SPECIMEN_METRICS.contains(metric)) {
            throw new ConfigLoadException(SPECIMEN_UNSUPPORTED + path + ".");
        }
        if (!specimen.isString() || !DepartmentDashboards.SPECIMENS.contains(specimen.asString())) {
            throw new ConfigLoadException(SPECIMEN_UNKNOWN + path + ".");
        }
        return specimen.asString();
    }

    private static List<JsonNode> dashboardEntries(JsonNode dashboard, String name, String path) {
        JsonNode array = dashboard.path(name);
        if (array.isMissingNode()) {
            return List.of();
        }
        if (!array.isArray()) {
            throw new ConfigLoadException("The dashboard's \"" + name + "\" must be an array: " + path + ".");
        }
        return array.values().stream().toList();
    }

    private static String metric(JsonNode entry, String path) {
        JsonNode metric = entry.path("metric");
        if (!metric.isString() || !DepartmentDashboards.METRICS.contains(metric.asString())) {
            throw new ConfigLoadException("A dashboard entry names an unknown metric: " + path + ".");
        }
        return metric.asString();
    }

    private static String dashboardTest(JsonNode entry, Set<String> testCodes, Set<String> retired, String path) {
        JsonNode test = entry.path("test");
        if (test.isMissingNode()) {
            return null;
        }
        if (!test.isString() || !testCodes.contains(test.asString())) {
            throw new ConfigLoadException("A dashboard entry must name a test of the department file: " + path + ".");
        }
        if (retired.contains(test.asString())) {
            throw new ConfigLoadException(DASHBOARD_RETIRED_TEST + path + ".");
        }
        return test.asString();
    }

    private static boolean compare(JsonNode entry, String path) {
        JsonNode compare = entry.path("compare");
        if (compare.isMissingNode()) {
            return false;
        }
        if (!compare.isString() || !compare.asString().equals("previous")) {
            throw new ConfigLoadException("A dashboard KPI compare must be \"previous\": " + path + ".");
        }
        return true;
    }

    private static boolean ci(JsonNode entry, String path) {
        JsonNode ci = entry.path("ci");
        if (ci.isMissingNode()) {
            return false;
        }
        if (!ci.isBoolean()) {
            throw new ConfigLoadException("A dashboard entry's ci must be true or false: " + path + ".");
        }
        return ci.booleanValue();
    }

    // ---- QC section ----

    /**
     * The optional {@code qc.tests} section (department-config skill): every entry names a test of this file once;
     * a numeric test has control {@code levels} (level 1-9, a lot number, a target mean and an SD above 0), a
     * qualitative test has {@code kitControls} (a name and an expected interpretation code of the test) or, if its
     * value field is a number, {@code limitControls} (a level, a name, a lot and one fixed kit limit each; S3.13 U4a,
     * D107; a numeric test never has them). These are the {@code qc_lot} CHECK constraints (V5, V31), checked at
     * startup so QC lots can be created from the file.
     *
     * <p>Fails closed: unknown keys anywhere in the section, a level {@code unit} other than the test's unit,
     * {@code rules} outside the six Westgard codes of the lab-qc-statistics skill, or a {@code frequency} other than
     * {@code daily} stop startup. {@code rules} and {@code frequency} are checked but not used yet (stage 2).
     *
     * <p>S2.16 (D69): a numeric test's current form must give its value field a {@code minimum} and a {@code maximum}
     * (the plausible range QC entry checks), and every level's target mean ±
     * {@value QcConfigDirectory#PLAUSIBLE_RANGE_MARGIN_SD} SD must lie inside it, so the range never refuses a reading
     * the Westgard rules should flag. Either failure stops startup.
     */
    private static List<QcTestFile> qc(String department, JsonNode root, List<TestFile> tests, String path) {
        JsonNode qc = root.path("qc");
        if (qc.isMissingNode()) {
            return List.of();
        }
        if (!qc.isObject() || !qc.path("tests").isArray()) {
            throw new ConfigLoadException("The QC section must be an object with a \"tests\" array: " + path + ".");
        }
        if (!QC_KEYS.containsAll(qc.propertyNames())) {
            throw new ConfigLoadException("The QC section has an unknown key: " + path + ".");
        }
        List<QcTestFile> entries = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode entry : qc.path("tests")) {
            String code = entry.isObject() ? entry.path("test").asString("") : "";
            TestFile test = tests.stream()
                    .filter(t -> t.code().equals(code))
                    .findFirst()
                    .orElseThrow(() -> new ConfigLoadException(
                            "A QC entry must name a test of the department file: " + path + "."));
            String where = "department " + department + ", test " + code;
            if (test.retired()) {
                throw new ConfigLoadException(QC_RETIRED_TEST + where + ".");
            }
            if (!seen.add(code)) {
                throw new ConfigLoadException("QC configuration listed twice: " + where + ".");
            }
            if (test.resultType() == ResultType.NUMERIC) {
                if (entry.has("limitControls")) {
                    throw new ConfigLoadException(LIMIT_ON_NUMERIC_TEST + where + ".");
                }
                entries.add(new QcTestFile(code, qcLevels(entry, test, where), List.of(), List.of()));
            } else if (entry.has("limitControls")) {
                entries.add(new QcTestFile(code, List.of(), List.of(), limitControls(entry, test, where)));
            } else {
                entries.add(new QcTestFile(code, List.of(), kitControls(entry, test, where), List.of()));
            }
        }
        return entries;
    }

    private static List<QcLevelFile> qcLevels(JsonNode entry, TestFile test, String where) {
        JsonNode levels = entry.path("levels");
        if (entry.has("kitControls") || !levels.isArray() || levels.isEmpty()) {
            throw new ConfigLoadException(
                    "The QC configuration of a numeric test needs control levels and no kit controls: " + where + ".");
        }
        if (!NUMERIC_QC_ENTRY_KEYS.containsAll(entry.propertyNames())) {
            throw new ConfigLoadException("A QC entry has an unknown key: " + where + ".");
        }
        checkRules(entry, where);
        JsonNode frequency = entry.path("frequency");
        if (!frequency.isMissingNode()
                && !(frequency.isString() && frequency.asString().equals("daily"))) {
            throw new ConfigLoadException("QC frequency must be \"daily\": " + where + ".");
        }
        // S2.16: QC entry refuses a reading outside the current form's plausible range, so a numeric QC test needs one.
        NumericRanges.Range plausible = test.current().plausibleRange();
        if (plausible == null) {
            throw new ConfigLoadException(QC_WITHOUT_PLAUSIBLE_RANGE + where + ".");
        }
        List<QcLevelFile> parsed = new ArrayList<>();
        Set<Integer> numbers = new HashSet<>();
        Set<String> lots = new HashSet<>();
        for (JsonNode level : levels) {
            if (!level.isObject() || !QC_LEVEL_KEYS.containsAll(level.propertyNames())) {
                throw new ConfigLoadException("A QC control level has an unknown key: " + where + ".");
            }
            JsonNode unit = level.path("unit");
            if (!unit.isMissingNode()
                    && !(unit.isString()
                            && unit.asString().equals(test.current().unit()))) {
                throw new ConfigLoadException("A QC control level's unit must be the test's unit: " + where + ".");
            }
            JsonNode number = level.path("level");
            JsonNode lot = level.path("lot");
            JsonNode mean = level.path("mean");
            JsonNode sd = level.path("sd");
            boolean valid = number.isIntegralNumber()
                    && number.canConvertToInt()
                    && number.intValue() >= 1
                    && number.intValue() <= 9
                    && lot.isString()
                    && !lot.asString().isBlank()
                    && mean.isNumber()
                    && sd.isNumber()
                    && sd.decimalValue().signum() > 0;
            if (!valid) {
                throw new ConfigLoadException("A QC control level needs a level from 1 to 9, a lot number, a target"
                        + " mean and a target SD above 0: " + where + ".");
            }
            if (!numbers.add(number.intValue()) || !lots.add(lot.asString())) {
                throw new ConfigLoadException("QC control levels and their lot numbers must be unique: " + where + ".");
            }
            if (!QcConfigDirectory.targetsFit(plausible, mean.decimalValue(), sd.decimalValue())) {
                throw new ConfigLoadException(
                        QC_TARGETS_OUTSIDE_PLAUSIBLE_RANGE + where + ", level " + number.intValue() + ".");
            }
            parsed.add(new QcLevelFile(number.intValue(), lot.asString(), mean.decimalValue(), sd.decimalValue()));
        }
        parsed.sort(Comparator.comparingInt(QcLevelFile::level));
        return parsed;
    }

    private static List<KitControlFile> kitControls(JsonNode entry, TestFile test, String where) {
        JsonNode controls = entry.path("kitControls");
        if (entry.has("levels") || !controls.isArray() || controls.isEmpty()) {
            throw new ConfigLoadException(
                    "The QC configuration of a qualitative test needs kit controls and no control levels: " + where
                            + ".");
        }
        if (!KIT_QC_ENTRY_KEYS.containsAll(entry.propertyNames())) {
            throw new ConfigLoadException("A QC entry has an unknown key: " + where + ".");
        }
        // Interpretation codes of the current version (checkMapping has made sure the field is a string enum).
        Set<String> codes = new HashSet<>();
        test.current()
                .schema()
                .path("properties")
                .path(test.interpretationField())
                .path("enum")
                .forEach(code -> codes.add(code.asString("")));
        List<KitControlFile> parsed = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (JsonNode control : controls) {
            if (!control.isObject() || !KIT_CONTROL_KEYS.containsAll(control.propertyNames())) {
                throw new ConfigLoadException("A kit control has an unknown key: " + where + ".");
            }
            JsonNode name = control.path("name");
            JsonNode expected = control.path("expected");
            if (!name.isString()
                    || name.asString().isBlank()
                    || !expected.isString()
                    || !codes.contains(expected.asString())
                    || !EXPECTED_CODE.matcher(expected.asString()).matches()) {
                throw new ConfigLoadException("A kit control needs a name and an expected value that is a code of"
                        + " the interpretation field: " + where + ".");
            }
            if (!names.add(name.asString())) {
                throw new ConfigLoadException("Kit control names must be unique: " + where + ".");
            }
            parsed.add(new KitControlFile(name.asString(), expected.asString()));
        }
        return parsed;
    }

    /**
     * The limit controls of a qualitative test (S3.13 U4a, D107): its value field is a number with {@code x-unit},
     * {@code x-decimals}, {@code minimum} and {@code maximum}; the entry has only {@code test} and {@code limitControls};
     * each control has a level from 1 to 9, a name and a lot number and exactly one of {@code below} or {@code above},
     * a number strictly inside the value field's range with no more decimals than its {@code x-decimals}; levels and
     * names are unique (the lot may repeat: one kit lot serves every control, as on the worksheet). These are the
     * {@code qc_lot} CHECKs of V31 and the evaluator's validation, checked at startup; every breach stops it with a
     * fixed message.
     */
    private static List<LimitControlFile> limitControls(JsonNode entry, TestFile test, String where) {
        JsonNode value = test.valueField() == null
                ? null
                : test.current().schema().path("properties").get(test.valueField());
        boolean numberField = value != null
                && value.path("type").asString("").equals("number")
                && value.path("x-unit").isString()
                && !value.path("x-unit").asString().isBlank()
                && isDisplayDecimals(value.path("x-decimals"))
                && test.current().plausibleRange() != null;
        if (!numberField) {
            throw new ConfigLoadException(LIMIT_WITHOUT_VALUE_FIELD + where + ".");
        }
        JsonNode controls = entry.path("limitControls");
        if (!LIMIT_QC_ENTRY_KEYS.containsAll(entry.propertyNames()) || !controls.isArray() || controls.isEmpty()) {
            throw new ConfigLoadException(LIMIT_ENTRY_SHAPE + where + ".");
        }
        NumericRanges.Range plausible = test.current().plausibleRange();
        int decimals = value.path("x-decimals").intValue();
        List<LimitControlFile> parsed = new ArrayList<>();
        Set<Integer> levels = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (JsonNode control : controls) {
            if (!control.isObject() || !LIMIT_CONTROL_KEYS.containsAll(control.propertyNames())) {
                throw new ConfigLoadException(LIMIT_CONTROL_UNKNOWN_KEY + where + ".");
            }
            JsonNode level = control.path("level");
            JsonNode name = control.path("name");
            JsonNode lot = control.path("lot");
            boolean valid = level.isIntegralNumber()
                    && level.canConvertToInt()
                    && level.intValue() >= 1
                    && level.intValue() <= 9
                    && name.isString()
                    && !name.asString().isBlank()
                    && lot.isString()
                    && !lot.asString().isBlank();
            if (!valid) {
                throw new ConfigLoadException(LIMIT_CONTROL_INVALID + where + ".");
            }
            JsonNode below = control.path("below");
            JsonNode above = control.path("above");
            if (below.isMissingNode() == above.isMissingNode()) {
                throw new ConfigLoadException(LIMIT_SIDE + where + ".");
            }
            QcConfigDirectory.Side side =
                    below.isMissingNode() ? QcConfigDirectory.Side.ABOVE : QcConfigDirectory.Side.BELOW;
            JsonNode limitNode = below.isMissingNode() ? above : below;
            if (!limitNode.isNumber()) {
                throw new ConfigLoadException(LIMIT_SIDE + where + ".");
            }
            if (!levels.add(level.intValue()) || !names.add(name.asString())) {
                throw new ConfigLoadException(LIMIT_DUPLICATE + where + ".");
            }
            BigDecimal limit = limitNode.decimalValue();
            if (limit.compareTo(plausible.low()) <= 0 || limit.compareTo(plausible.high()) >= 0) {
                throw new ConfigLoadException(
                        LIMIT_OUTSIDE_PLAUSIBLE_RANGE + where + ", level " + level.intValue() + ".");
            }
            if (limit.stripTrailingZeros().scale() > decimals) {
                throw new ConfigLoadException(LIMIT_TOO_MANY_DECIMALS + where + ", level " + level.intValue() + ".");
            }
            parsed.add(new LimitControlFile(level.intValue(), name.asString(), lot.asString(), side, limit));
        }
        parsed.sort(Comparator.comparingInt(LimitControlFile::level));
        return parsed;
    }

    /** {@code rules}, if present: distinct codes out of the six Westgard rules (lab-qc-statistics skill). */
    private static void checkRules(JsonNode entry, String where) {
        JsonNode rules = entry.path("rules");
        if (rules.isMissingNode()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        boolean valid = rules.isArray()
                && rules.values().stream()
                        .allMatch(rule -> rule.isString()
                                && WESTGARD_RULES.contains(rule.asString())
                                && seen.add(rule.asString()));
        if (!valid) {
            throw new ConfigLoadException(
                    "QC rules must be distinct codes out of 1-2s, 1-3s, 2-2s, R-4s, 4-1s and" + " 10x: " + where + ".");
        }
    }

    private TestFile test(String department, JsonNode entry, String path, AntibioticListFile antibiotics) {
        if (!entry.isObject()) {
            throw new ConfigLoadException("Test entry is not a JSON object: " + path + ".");
        }
        String code = requiredText(entry, "code", path);
        if (!isCode(code)) {
            throw new ConfigLoadException("Test code is not a valid code in " + path + ".");
        }
        String where = "department " + department + ", test " + code;
        String name = requiredText(entry, "name", where);
        boolean retired = retired(entry, where);
        ResultType resultType = switch (requiredText(entry, "resultType", where)) {
            case "numeric" -> ResultType.NUMERIC;
            case "qualitative" -> ResultType.QUALITATIVE;
            default ->
                throw new ConfigLoadException("resultType must be \"numeric\" or \"qualitative\": " + where + ".");
        };
        Matcher ref = FORM_REF.matcher(requiredText(entry, "formSchema", where));
        if (!ref.matches() || !ref.group(1).equals(department) || !ref.group(2).equals(code)) {
            throw new ConfigLoadException(
                    "formSchema must be forms/" + department + "/" + code + ".v<N>: " + where + ".");
        }
        int referenced = Integer.parseInt(ref.group(3));
        String valueField = optionalText(entry, "valueField", where);
        String interpretationField = optionalText(entry, "interpretationField", where);
        String isolatesField = optionalText(entry, "isolatesField", where);
        List<String> positive = codes(entry, "positiveValues", where);
        List<String> excluded = codes(entry, "excludeFromPositivityDenominator", where);

        SortedMap<Integer, FormVersion> versions = new TreeMap<>();
        for (Map.Entry<Integer, Resource> version :
                versionFiles(department, code).entrySet()) {
            FormVersion form =
                    formVersion(department, code, version.getKey(), version.getValue(), resultType, valueField);
            // The mapping is per test, so it holds for every version (results entered on any of them use it).
            checkMapping(
                    where + ", version " + form.version(),
                    form.schema(),
                    resultType,
                    valueField,
                    interpretationField,
                    positive,
                    excluded);
            checkIsolates(
                    where + ", version " + form.version(),
                    form.schema(),
                    resultType,
                    isolatesField,
                    antibiotics,
                    form.version() == referenced);
            versions.put(version.getKey(), form);
        }
        if (!versions.containsKey(referenced)) {
            throw new ConfigLoadException("The form schema file the department file references is missing: " + where
                    + ", version " + referenced + ".");
        }
        if (versions.lastKey() != referenced) {
            throw new ConfigLoadException("The department file must reference the newest form schema version: "
                    + where + " references version " + referenced + " but version " + versions.lastKey()
                    + " exists.");
        }
        return new TestFile(
                code,
                name,
                retired,
                resultType,
                valueField,
                interpretationField,
                isolatesField,
                positive,
                excluded,
                referenced,
                versions);
    }

    /**
     * The optional {@code retired} flag of a test (S2.15): absent means false; present, it must be a JSON boolean
     * (anything else, null included, stops startup). A retired test keeps its row, its published form versions and its
     * positivity rule for the results already entered on it, but is never offered for new results or QC runs, and no
     * dashboard or QC entry may name it (the synthetic seed refuses one too).
     */
    private static boolean retired(JsonNode entry, String where) {
        JsonNode flag = entry.get("retired");
        if (flag == null) {
            return false;
        }
        if (!flag.isBoolean()) {
            throw new ConfigLoadException(
                    "A test's \"retired\" must be true or false (a JSON boolean): " + where + ".");
        }
        return flag.booleanValue();
    }

    /** Version number to schema file, for every {@code forms/<dept>/<test>.v<N>.schema.json}. */
    private SortedMap<Integer, Resource> versionFiles(String department, String test) {
        Pattern name = Pattern.compile("^" + Pattern.quote(test) + "\\.v([1-9][0-9]{0,5})\\.schema\\.json$");
        SortedMap<Integer, Resource> files = new TreeMap<>();
        for (Resource file : resources("forms/" + department + "/" + test + ".v*.schema.json")) {
            Matcher matcher = name.matcher(file.getFilename());
            if (!matcher.matches()) {
                throw new ConfigLoadException("Unexpected form schema file name: forms/" + department + "/"
                        + file.getFilename() + " (expected " + test + ".v<N>.schema.json).");
            }
            files.put(Integer.parseInt(matcher.group(1)), file);
        }
        return files;
    }

    // ---- one form schema version ----

    private FormVersion formVersion(
            String department, String test, int version, Resource schemaFile, ResultType type, String valueField) {
        String where = "department " + department + ", test " + test + ", version " + version;
        String base = "forms/" + department + "/" + test + ".v" + version;
        JsonNode schema = readObject(schemaFile, base + ".schema.json");
        Resource uiFile = resolver.getResource(location + base + ".ui.json");
        if (!uiFile.exists()) {
            throw new ConfigLoadException("UI layout file missing: " + base + ".ui.json.");
        }
        JsonNode ui = readObject(uiFile, base + ".ui.json");

        if (!FormSchemaDialect.DRAFT_2020_12.equals(schema.path("$schema").asString(""))) {
            throw new ConfigLoadException("Form schema must declare $schema draft 2020-12: " + where + ".");
        }
        String expectedId = "nphrl:" + department + "/" + test + "/v" + version;
        if (!expectedId.equals(schema.path("$id").asString(""))) {
            throw new ConfigLoadException("Form schema $id must be " + expectedId + ": " + where + ".");
        }
        if (!"object".equals(schema.path("type").asString(""))
                || !schema.path("properties").isObject()) {
            throw new ConfigLoadException("Form schema must be an object schema with properties: " + where + ".");
        }
        // Values first (official meta-schema), then unknown keywords (strict dialect), then our allow-list.
        List<String> metaSchemaViolations = FormSchemaDialect.metaSchemaViolations(schema);
        if (!metaSchemaViolations.isEmpty()) {
            throw new ConfigLoadException("Form schema is not a valid draft 2020-12 schema (meta-schema "
                    + metaSchemaViolations.get(0) + "): " + where + ".");
        }
        try {
            FormSchemaDialect.compile(schema);
        } catch (RuntimeException e) {
            throw new ConfigLoadException(
                    "Form schema is not valid in the strict draft 2020-12 dialect (unknown keyword or invalid "
                            + "schema): " + where + ".",
                    e);
        }
        List<String> violations = SchemaConventionChecker.violations(schema);
        if (!violations.isEmpty()) {
            throw new ConfigLoadException(
                    "Form schema breaks the Ajv strict-mode conventions (" + violations.get(0) + "): " + where + ".");
        }
        checkUi(where, version, schema, ui);

        String unit = null;
        Integer decimals = null;
        JsonNode valueProperty =
                valueField == null ? null : schema.path("properties").get(valueField);
        if (type == ResultType.NUMERIC && valueProperty != null) {
            // Shapes are already checked by SchemaConventionChecker; presence by checkMapping.
            unit = valueProperty.path("x-unit").isString()
                    ? valueProperty.path("x-unit").asString()
                    : null;
            decimals = isDisplayDecimals(valueProperty.path("x-decimals"))
                    ? valueProperty.path("x-decimals").intValue()
                    : null;
        }
        NumericRanges ranges = NumericRanges.NONE;
        NumericRanges.Range plausible = null;
        if (valueProperty != null) {
            ranges = ranges(where, valueProperty);
            checkRangeConsistency(where, valueProperty, ranges);
            plausible = plausibleRange(where, valueProperty);
        }

        ObjectNode published = JSON.createObjectNode();
        published.set("schema", schema);
        published.set("ui", ui);
        return new FormVersion(
                version,
                schema,
                ui,
                CanonicalJson.sha256(CanonicalJson.write(published)),
                unit,
                decimals,
                ranges,
                plausible);
    }

    /**
     * The value field's plausible range (S2.16): its {@code minimum} and {@code maximum}, both included; null unless
     * both are present. A minimum above the maximum stops startup (no value could ever be entered).
     */
    private static NumericRanges.Range plausibleRange(String where, JsonNode property) {
        BigDecimal minimum = bound(property, "minimum");
        BigDecimal maximum = bound(property, "maximum");
        if (minimum == null || maximum == null) {
            return null;
        }
        if (minimum.compareTo(maximum) > 0) {
            throw new ConfigLoadException("The value field's minimum is above its maximum: " + where + ".");
        }
        return new NumericRanges.Range(minimum, maximum);
    }

    private static void checkUi(String where, int version, JsonNode schema, JsonNode ui) {
        Set<String> fields = new LinkedHashSet<>(schema.path("properties").propertyNames());
        if (!UI_KEYS.containsAll(ui.propertyNames())) {
            throw new ConfigLoadException("UI layout has an unknown top-level key: " + where + ".");
        }
        if (!ui.path("version").isIntegralNumber() || ui.path("version").intValue() != version) {
            throw new ConfigLoadException("UI layout version must equal the file version: " + where + ".");
        }
        JsonNode layout = ui.path("layout");
        if (!layout.isArray() || layout.isEmpty()) {
            throw new ConfigLoadException("UI layout has no sections: " + where + ".");
        }
        List<String> laidOut = new ArrayList<>();
        for (JsonNode section : layout) {
            if (!"section".equals(section.path("type").asString(""))
                    || section.path("title").asString("").isBlank()
                    || !section.path("fields").isArray()
                    || section.path("fields").isEmpty()) {
                throw new ConfigLoadException(
                        "UI layout section needs type \"section\", a title and fields: " + where + ".");
            }
            section.path("fields").forEach(field -> laidOut.add(field.asString("")));
        }
        if (laidOut.size() != new HashSet<>(laidOut).size() || !new HashSet<>(laidOut).equals(fields)) {
            throw new ConfigLoadException("UI layout must list every schema field exactly once: " + where + ".");
        }
        JsonNode widgets = ui.path("widgets");
        if (!widgets.isMissingNode()) {
            if (!widgets.isObject()
                    || !fields.containsAll(widgets.propertyNames())
                    || !widgets.values().stream().allMatch(w -> WIDGETS.contains(w.asString("")))) {
                throw new ConfigLoadException(
                        "UI widgets must name schema fields and allowed widget types: " + where + ".");
            }
        }
    }

    /**
     * The typed-column mapping of the current version (plan §2.3): numeric tests map a {@code number} value field
     * with {@code x-unit} and {@code x-decimals}; qualitative tests map a coded interpretation field and may map a
     * numeric value field (e.g. the RPR titre).
     */
    private static void checkMapping(
            String where,
            JsonNode schema,
            ResultType type,
            String valueField,
            String interpretationField,
            List<String> positive,
            List<String> excluded) {
        JsonNode properties = schema.path("properties");
        if (valueField != null) {
            String valueType = properties.path(valueField).path("type").asString("");
            if (!properties.has(valueField) || !(valueType.equals("number") || valueType.equals("integer"))) {
                throw new ConfigLoadException("valueField must name a number field of the schema: " + where + ".");
            }
        }
        if (type == ResultType.NUMERIC) {
            if (valueField == null
                    || !properties.path(valueField).path("type").asString("").equals("number")) {
                throw new ConfigLoadException("A numeric test needs a number valueField: " + where + ".");
            }
            JsonNode value = properties.path(valueField);
            JsonNode unit = value.path("x-unit");
            if (!unit.isString() || unit.asString().isBlank()) {
                throw new ConfigLoadException("The value field of a numeric test needs x-unit: " + where + ".");
            }
            if (!isDisplayDecimals(value.path("x-decimals"))) {
                throw new ConfigLoadException(
                        "The value field of a numeric test needs x-decimals between 0 and 6: " + where + ".");
            }
            if (interpretationField != null || !positive.isEmpty() || !excluded.isEmpty()) {
                throw new ConfigLoadException("A numeric test has no interpretationField, positiveValues or "
                        + "excludeFromPositivityDenominator: " + where + ".");
            }
            return;
        }
        JsonNode interpretation = interpretationField == null ? null : properties.get(interpretationField);
        if (interpretation == null
                || !interpretation.path("type").asString("").equals("string")
                || !interpretation.path("enum").isArray()) {
            throw new ConfigLoadException(
                    "A qualitative test needs an interpretationField with an enum of codes: " + where + ".");
        }
        Set<String> enumCodes = new HashSet<>();
        interpretation.path("enum").forEach(code -> enumCodes.add(code.asString("")));
        if (positive.isEmpty() || !enumCodes.containsAll(positive) || !enumCodes.containsAll(excluded)) {
            throw new ConfigLoadException("positiveValues (at least one) and excludeFromPositivityDenominator must be"
                    + " codes of the interpretation field: " + where + ".");
        }
        if (positive.stream().anyMatch(excluded::contains)) {
            throw new ConfigLoadException(
                    "A positive code cannot be excluded from the positivity denominator: " + where + ".");
        }
    }

    /**
     * The isolates mapping (S3b.4): {@code isolatesField} names a repeatable group of at most {@value #MAX_ISOLATES}
     * isolates ({@code result_isolate} positions 1-3, V29) whose entries have exactly {@code organism} (a string enum of
     * codes in the {@code result_isolate} format, with {@code x-enum-groups}), {@code screen_complete} (boolean; both
     * required) and {@code phenotypes} (an array of enum within {@link #ISOLATE_PHENOTYPES}, with
     * {@code x-eligible-groups}). The form's rules must then agree with its hints, which the form renderer uses to show
     * and clear phenotypes: for every organism and phenotype, an isolate with a complete screen accepts the phenotype
     * exactly when the organism's group is eligible for it, a complete screen needs {@code phenotypes} (empty when none
     * was detected), and an incomplete screen accepts no phenotypes at all. Checked by validating each case against the
     * compiled entry schema, so a version whose rules and hints disagree never loads.
     *
     * <p>S3b.13: an isolate may also have {@code susceptibility}, its per-antibiotic results ({@link
     * #checkSusceptibility}).
     *
     * @param antibiotics the antibiotic reference list ({@code antibiotics.json})
     * @param current whether this is the version the department file references (new results are entered on it)
     */
    private static void checkIsolates(
            String where,
            JsonNode schema,
            ResultType type,
            String isolatesField,
            AntibioticListFile antibiotics,
            boolean current) {
        if (isolatesField == null) {
            return;
        }
        if (type != ResultType.QUALITATIVE) {
            throw new ConfigLoadException("Only a qualitative test may map an isolatesField: " + where + ".");
        }
        JsonNode field = schema.path("properties").path(isolatesField);
        JsonNode items = field.path("items");
        JsonNode max = field.path("maxItems");
        if (!field.path("type").asString("").equals("array")
                || !items.path("type").asString("").equals("object")
                || !max.isIntegralNumber()
                || !max.canConvertToInt()
                || max.intValue() < 1
                || max.intValue() > MAX_ISOLATES) {
            throw new ConfigLoadException(
                    "isolatesField must name a repeatable group of 1 to " + MAX_ISOLATES + " isolates: " + where + ".");
        }
        JsonNode properties = items.path("properties");
        Set<String> required = new HashSet<>();
        items.path("required").forEach(name -> required.add(name.asString("")));
        JsonNode organism = properties.path("organism");
        JsonNode phenotypes = properties.path("phenotypes");
        Set<String> fields = new HashSet<>(properties.propertyNames());
        fields.remove(SUSCEPTIBILITY);
        boolean shaped = ISOLATE_FIELDS.equals(fields)
                && (!properties.has(SUSCEPTIBILITY)
                        || properties
                                .path(SUSCEPTIBILITY)
                                .path("type")
                                .asString("")
                                .equals("object"))
                && required.containsAll(Set.of("organism", "screen_complete"))
                && organism.path("type").asString("").equals("string")
                && organism.path("enum").isArray()
                && organism.path("x-enum-groups").isObject()
                && organism.path("enum").values().stream()
                        .allMatch(code -> code.isString()
                                && EXPECTED_CODE.matcher(code.asString()).matches())
                && properties.path("screen_complete").path("type").asString("").equals("boolean")
                && phenotypes.path("type").asString("").equals("array")
                && phenotypes.path("x-eligible-groups").isObject()
                && phenotypes.path("items").path("enum").isArray()
                && phenotypes.path("items").path("enum").values().stream()
                        .allMatch(code -> code.isString() && ISOLATE_PHENOTYPES.contains(code.asString()));
        if (!shaped) {
            throw new ConfigLoadException("An isolate must have exactly organism (coded, with x-enum-groups),"
                    + " screen_complete and phenotypes (out of " + String.join(", ", new TreeSet<>(ISOLATE_PHENOTYPES))
                    + ", with x-eligible-groups), and optionally susceptibility (an object); organism and"
                    + " screen_complete required: " + where + ".");
        }
        Schema entry = FormSchemaDialect.compile(items);
        JsonNode eligible = phenotypes.path("x-eligible-groups");
        for (JsonNode code : organism.path("enum")) {
            String organismCode = code.asString();
            String group = organism.path("x-enum-groups").path(organismCode).asString("");
            expect(entry, isolate(organismCode, false, null), true, where, organismCode, "no screen");
            expect(entry, isolate(organismCode, true, null), false, where, organismCode, "no phenotypes list");
            expect(entry, isolate(organismCode, true, List.of()), true, where, organismCode, "none detected");
            for (JsonNode value : phenotypes.path("items").path("enum")) {
                String phenotype = value.asString();
                boolean applies = eligible.path(phenotype).values().stream()
                        .anyMatch(name -> name.asString("").equals(group));
                expect(entry, isolate(organismCode, true, List.of(phenotype)), applies, where, organismCode, phenotype);
                expect(entry, isolate(organismCode, false, List.of(phenotype)), false, where, organismCode, phenotype);
            }
        }
        if (properties.has(SUSCEPTIBILITY)) {
            checkSusceptibility(where, items, entry, antibiotics, current);
        }
    }

    /**
     * An isolate's susceptibility results (S3b.13; plan "Loader checks" 2 to 7): an object with one property per
     * antibiotic (title its reference name, values exactly S, I and R) and the hints {@code x-panels} (each organism
     * group's antibiotics, in order, with its caption as runs of text), {@code x-panel-exclusions}, {@code x-urine-only},
     * {@code x-breakpoints} and optionally {@code x-illustrative-panel}. Checked here, in order:
     *
     * <ol>
     *   <li>the shape (properties with S, I and R; {@code x-panels} and {@code x-breakpoints} present);
     *   <li>every {@code x-panels} entry has exactly {@code group} (a group of the organism enum, once), {@code label}
     *       (a non-empty list of runs with exactly a non-empty {@code text} and a boolean {@code italic}, whose joined
     *       text is not blank) and {@code antibiotics} (a non-empty list of distinct codes);
     *   <li>every code of the properties and hints is a row of {@code antibiotics.json}; in the current version only,
     *       each property's title equals that row's name and every such row is active. An older, published version
     *       is frozen: it keeps loading after an antibiotic is renamed (its titles stay as published) or made
     *       inactive;
     *   <li>the properties are exactly the antibiotics on the panels;
     *   <li>every {@code x-panel-exclusions} key is an organism of a group with a panel, and every code it lists is on
     *       that panel, once;
     *   <li>every {@code x-urine-only} code is on some panel, once;
     *   <li>for every organism and antibiotic, the entry schema accepts a result exactly when the antibiotic is on the
     *       organism group's panel and not excluded for the organism; and {@code susceptibility: {}} is accepted
     *       exactly for the organisms whose group has a panel.
     * </ol>
     */
    private static void checkSusceptibility(
            String where, JsonNode items, Schema entry, AntibioticListFile antibiotics, boolean current) {
        JsonNode organism = items.path("properties").path("organism");
        JsonNode susceptibility = items.path("properties").path(SUSCEPTIBILITY);
        JsonNode properties = susceptibility.path("properties");
        JsonNode breakpoints = susceptibility.path("x-breakpoints");
        boolean shaped = susceptibility.path("x-panels").isArray()
                && breakpoints.isString()
                && !breakpoints.asString().isBlank()
                && properties.isObject()
                && !properties.isEmpty()
                && properties.values().stream()
                        .allMatch(property -> property.path("title").isString()
                                && property.path("enum").isArray()
                                && property.path("enum").size() == INTERPRETATIONS.size()
                                && property.path("enum").values().stream()
                                        .allMatch(
                                                value -> value.isString() && INTERPRETATIONS.contains(value.asString()))
                                && new HashSet<>(strings(property.path("enum"))).size() == INTERPRETATIONS.size());
        if (!shaped) {
            throw new ConfigLoadException(SUSCEPTIBILITY_SHAPE + where + ".");
        }

        // The organism groups of the form, and the panels.
        Map<String, String> groupOf = new java.util.LinkedHashMap<>();
        organism.path("x-enum-groups")
                .properties()
                .forEach(e -> groupOf.put(e.getKey(), e.getValue().asString("")));
        Map<String, List<String>> panels = new java.util.LinkedHashMap<>();
        for (JsonNode panel : susceptibility.path("x-panels")) {
            if (!panelShaped(panel, new HashSet<>(groupOf.values()))
                    || panels.containsKey(panel.path("group").asString())) {
                throw new ConfigLoadException(PANEL_SHAPE + where + ".");
            }
            panels.put(panel.path("group").asString(), strings(panel.path("antibiotics")));
        }

        // Every code is a row of the antibiotic list. Only the current version must title each result with the row's
        // name and use active rows: an older version is frozen (published, checksum-checked), so a later rename or
        // deactivation in the list must not stop it loading.
        JsonNode exclusions = susceptibility.path("x-panel-exclusions");
        JsonNode urineOnly = susceptibility.path("x-urine-only");
        Set<String> codes = new LinkedHashSet<>(properties.propertyNames());
        panels.values().forEach(codes::addAll);
        exclusions.values().forEach(list -> codes.addAll(strings(list)));
        codes.addAll(strings(urineOnly));
        for (String code : codes) {
            AntibioticFile antibiotic = antibiotics
                    .find(code)
                    .orElseThrow(() -> new ConfigLoadException(ANTIBIOTIC_UNKNOWN + " (" + code + "): " + where + "."));
            if (current
                    && properties.has(code)
                    && !properties.path(code).path("title").asString().equals(antibiotic.name())) {
                throw new ConfigLoadException(ANTIBIOTIC_TITLE + " (" + code + "): " + where + ".");
            }
            if (current && !antibiotic.active()) {
                throw new ConfigLoadException(ANTIBIOTIC_INACTIVE + " (" + code + "): " + where + ".");
            }
        }

        // The properties are exactly the antibiotics on the panels.
        Set<String> onPanels = new HashSet<>();
        panels.values().forEach(onPanels::addAll);
        if (!onPanels.equals(new HashSet<>(properties.propertyNames()))) {
            throw new ConfigLoadException(PANEL_PROPERTIES + where + ".");
        }

        // Exclusions: an organism of a group with a panel, codes from that panel, each once.
        Map<String, Set<String>> excluded = new java.util.HashMap<>();
        for (Map.Entry<String, JsonNode> exclusion : exclusions.properties()) {
            List<String> panel = panels.get(groupOf.get(exclusion.getKey()));
            JsonNode list = exclusion.getValue();
            List<String> listed = strings(list);
            boolean valid = panel != null
                    && list.isArray()
                    && !list.isEmpty()
                    && listed.size() == list.size()
                    && new HashSet<>(listed).size() == listed.size()
                    && panel.containsAll(listed);
            if (!valid) {
                throw new ConfigLoadException(PANEL_EXCLUSIONS + where + ".");
            }
            excluded.put(exclusion.getKey(), Set.copyOf(listed));
        }

        // Urine-only codes are on some panel, each once.
        List<String> urine = strings(urineOnly);
        if (urine.size() != urineOnly.size()
                || new HashSet<>(urine).size() != urine.size()
                || !onPanels.containsAll(urine)) {
            throw new ConfigLoadException(URINE_ONLY + where + ".");
        }

        // The rules agree with the hints, for every organism and antibiotic.
        for (Map.Entry<String, String> organismGroup : groupOf.entrySet()) {
            String organismCode = organismGroup.getKey();
            List<String> panel = panels.get(organismGroup.getValue());
            Set<String> off = excluded.getOrDefault(organismCode, Set.of());
            for (String code : properties.propertyNames()) {
                boolean reported = panel != null && panel.contains(code) && !off.contains(code);
                expectSusceptibility(entry, organismCode, Map.of(code, "S"), reported, where, code);
            }
            expectSusceptibility(entry, organismCode, Map.of(), panel != null, where, "no results");
        }
    }

    /**
     * One {@code x-panels} entry: exactly {@code group}, {@code label} and {@code antibiotics}; the group one of
     * {@code groups}; the label a non-empty list of runs with exactly a non-empty {@code text} and a boolean
     * {@code italic}, whose joined text is not blank; the antibiotics a non-empty list of distinct codes.
     */
    private static boolean panelShaped(JsonNode panel, Set<String> groups) {
        if (!panel.isObject() || !PANEL_KEYS.equals(new HashSet<>(panel.propertyNames()))) {
            return false;
        }
        JsonNode group = panel.path("group");
        JsonNode label = panel.path("label");
        JsonNode codes = panel.path("antibiotics");
        if (!group.isString() || !groups.contains(group.asString()) || !label.isArray() || label.isEmpty()) {
            return false;
        }
        StringBuilder joined = new StringBuilder();
        for (JsonNode run : label) {
            if (!run.isObject()
                    || !RUN_KEYS.equals(new HashSet<>(run.propertyNames()))
                    || !run.path("text").isString()
                    || run.path("text").asString().isEmpty()
                    || !run.path("italic").isBoolean()) {
                return false;
            }
            joined.append(run.path("text").asString());
        }
        List<String> listed = strings(codes);
        return !joined.toString().isBlank()
                && codes.isArray()
                && !codes.isEmpty()
                && listed.size() == codes.size()
                && new HashSet<>(listed).size() == listed.size();
    }

    private static void expectSusceptibility(
            Schema entry, String organism, Map<String, String> results, boolean valid, String where, String what) {
        ObjectNode isolate = isolate(organism, false, null);
        ObjectNode letters = isolate.putObject(SUSCEPTIBILITY);
        results.forEach(letters::put);
        if (entry.validate(isolate).isEmpty() != valid) {
            throw new ConfigLoadException(
                    SUSCEPTIBILITY_RULES + " (organism " + organism + ", " + what + "): " + where + ".");
        }
    }

    /** The string values of an array node, in order (anything else gives nothing). */
    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        if (array != null && array.isArray()) {
            array.values().forEach(value -> {
                if (value.isString()) {
                    values.add(value.asString());
                }
            });
        }
        return values;
    }

    /** One isolate document; {@code phenotypes} null leaves the field out. */
    private static ObjectNode isolate(String organism, boolean screenComplete, List<String> phenotypes) {
        ObjectNode isolate = JSON.createObjectNode();
        isolate.put("organism", organism);
        isolate.put("screen_complete", screenComplete);
        if (phenotypes != null) {
            ArrayNode values = isolate.putArray("phenotypes");
            phenotypes.forEach(values::add);
        }
        return isolate;
    }

    private static void expect(
            Schema entry, JsonNode isolate, boolean valid, String where, String organism, String phenotype) {
        if (entry.validate(isolate).isEmpty() != valid) {
            throw new ConfigLoadException("The form's isolate rules disagree with its x-enum-groups and"
                    + " x-eligible-groups hints (organism " + organism + ", " + phenotype + "): " + where + ".");
        }
    }

    /** Parses {@code x-reference-range} (common or {@code bySex}) and {@code x-critical-range}. */
    private static NumericRanges ranges(String where, JsonNode property) {
        try {
            NumericRanges.Range common = null;
            NumericRanges.Range female = null;
            NumericRanges.Range male = null;
            JsonNode reference = property.path("x-reference-range");
            if (!reference.isMissingNode()) {
                if (reference.has("bySex")) {
                    require(Set.of("bySex").equals(new HashSet<>(reference.propertyNames())));
                    JsonNode bySex = reference.path("bySex");
                    require(Set.of("F", "M").equals(new HashSet<>(bySex.propertyNames())));
                    female = range(where, bySex.path("F"));
                    male = range(where, bySex.path("M"));
                } else {
                    common = range(where, reference);
                }
            }
            BigDecimal criticalLow = null;
            BigDecimal criticalHigh = null;
            JsonNode critical = property.path("x-critical-range");
            if (!critical.isMissingNode()) {
                require(critical.isObject() && !critical.isEmpty());
                require(Set.of("low", "high").containsAll(critical.propertyNames()));
                criticalLow = critical.has("low") ? number(critical.path("low")) : null;
                criticalHigh = critical.has("high") ? number(critical.path("high")) : null;
            }
            return new NumericRanges(common, female, male, criticalLow, criticalHigh);
        } catch (IllegalArgumentException e) {
            throw new ConfigLoadException(
                    "x-reference-range or x-critical-range of the value field is malformed: " + where + ".");
        }
    }

    private static NumericRanges.Range range(String where, JsonNode node) {
        require(node.isObject() && Set.of("low", "high").equals(new HashSet<>(node.propertyNames())));
        BigDecimal low = number(node.path("low"));
        BigDecimal high = number(node.path("high"));
        if (low.compareTo(high) > 0) {
            throw new ConfigLoadException(RANGES_INCONSISTENT + where + ".");
        }
        return new NumericRanges.Range(low, high);
    }

    /**
     * For the common reference range or each sex's: critical low &lt; reference low &lt;= reference high &lt;
     * critical high (where present); critical low &lt; critical high without a reference range; and every limit
     * within the field's {@code minimum}/{@code maximum} ({@code exclusiveMinimum}/{@code exclusiveMaximum}
     * strictly).
     */
    private static void checkRangeConsistency(String where, JsonNode property, NumericRanges ranges) {
        List<NumericRanges.Range> references = new ArrayList<>();
        if (ranges.common() != null) {
            references.add(ranges.common());
        }
        if (ranges.bySex()) {
            references.add(ranges.female());
            references.add(ranges.male());
        }
        BigDecimal criticalLow = ranges.criticalLow();
        BigDecimal criticalHigh = ranges.criticalHigh();
        boolean consistent = true;
        List<BigDecimal> limits = new ArrayList<>();
        for (NumericRanges.Range reference : references) {
            limits.add(reference.low());
            limits.add(reference.high());
            consistent &= criticalLow == null || criticalLow.compareTo(reference.low()) < 0;
            consistent &= criticalHigh == null || reference.high().compareTo(criticalHigh) < 0;
        }
        if (references.isEmpty() && criticalLow != null && criticalHigh != null) {
            consistent &= criticalLow.compareTo(criticalHigh) < 0;
        }
        if (criticalLow != null) {
            limits.add(criticalLow);
        }
        if (criticalHigh != null) {
            limits.add(criticalHigh);
        }
        BigDecimal minimum = bound(property, "minimum");
        BigDecimal maximum = bound(property, "maximum");
        BigDecimal exclusiveMinimum = bound(property, "exclusiveMinimum");
        BigDecimal exclusiveMaximum = bound(property, "exclusiveMaximum");
        for (BigDecimal limit : limits) {
            consistent &= minimum == null || limit.compareTo(minimum) >= 0;
            consistent &= maximum == null || limit.compareTo(maximum) <= 0;
            consistent &= exclusiveMinimum == null || limit.compareTo(exclusiveMinimum) > 0;
            consistent &= exclusiveMaximum == null || limit.compareTo(exclusiveMaximum) < 0;
        }
        if (!consistent) {
            throw new ConfigLoadException(RANGES_INCONSISTENT + where + ".");
        }
    }

    private static BigDecimal bound(JsonNode property, String keyword) {
        JsonNode value = property.path(keyword);
        return value.isNumber() ? value.decimalValue() : null;
    }

    /** An integer node from 0 to 6, checked without narrowing (4294967296 is not 0). */
    private static boolean isDisplayDecimals(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 0 && node.intValue() <= 6;
    }

    private static BigDecimal number(JsonNode node) {
        require(node.isNumber());
        return node.decimalValue();
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw new IllegalArgumentException("malformed range");
        }
    }

    // ---- JSON helpers ----

    private Resource[] resources(String pattern) {
        try {
            return resolver.getResources(location + pattern);
        } catch (IOException e) {
            throw new ConfigLoadException("Configuration files could not be listed: " + pattern + ".", e);
        }
    }

    /**
     * A configuration file parsed strictly (duplicate keys refused, decimals kept as written) as a JSON object, every
     * number within bounds; also {@link ReferenceReleaseReader}'s parse, so a release file is read exactly as every
     * other configuration file (M6.1).
     */
    static JsonNode readObject(Resource file, String path) {
        JsonNode node;
        try (InputStream in = file.getInputStream()) {
            node = JSON.readTree(in);
        } catch (IOException | JacksonException e) {
            throw new ConfigLoadException("Configuration file is not readable JSON: " + path + ".", e);
        }
        if (node == null || !node.isObject()) {
            throw new ConfigLoadException("Configuration file must hold a JSON object: " + path + ".");
        }
        refuseNumbersOutOfBounds(node, "", path);
        return node;
    }

    /**
     * Every number of a parsed file within the request reader's bounds (plan M2.16; deferred item 51): the same
     * check, {@link JsonRequestReader#numberWithinBounds}, right after the parse and before any validation or
     * publication, so no field needs to be named. The refusal names the file and the node's JSON Pointer, never the
     * number.
     */
    private static void refuseNumbersOutOfBounds(JsonNode node, String pointer, String path) {
        if (node.isNumber()) {
            if (!JsonRequestReader.numberWithinBounds(node)) {
                throw new ConfigLoadException(
                        NUMBER_OUT_OF_BOUNDS + ": " + path + " at " + (pointer.isEmpty() ? "/" : pointer) + ".");
            }
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> member : node.properties()) {
                refuseNumbersOutOfBounds(member.getValue(), pointer + "/" + pointerToken(member.getKey()), path);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++) {
                refuseNumbersOutOfBounds(node.get(i), pointer + "/" + i, path);
            }
        }
    }

    /** A member name as a JSON Pointer token (RFC 6901: {@code ~} as {@code ~0}, {@code /} as {@code ~1}). */
    private static String pointerToken(String name) {
        return name.replace("~", "~0").replace("/", "~1");
    }

    private static String requiredText(JsonNode node, String field, String where) {
        JsonNode value = node.path(field);
        if (!value.isString() || value.asString().isBlank()) {
            throw new ConfigLoadException("\"" + field + "\" is missing or empty: " + where + ".");
        }
        return value.asString();
    }

    private static String optionalText(JsonNode node, String field, String where) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        if (!value.isString() || value.asString().isBlank()) {
            throw new ConfigLoadException("\"" + field + "\" must be a field name or null: " + where + ".");
        }
        return value.asString();
    }

    private static List<String> codes(JsonNode node, String field, String where) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return List.of();
        }
        if (!value.isArray() || !value.values().stream().allMatch(JsonNode::isString)) {
            throw new ConfigLoadException("\"" + field + "\" must be an array of codes: " + where + ".");
        }
        List<String> codes = new ArrayList<>();
        value.forEach(code -> codes.add(code.asString()));
        if (codes.size() != new HashSet<>(codes).size()) {
            throw new ConfigLoadException("\"" + field + "\" lists a code twice: " + where + ".");
        }
        return codes;
    }

    private static boolean isCode(String code) {
        return code.length() <= MAX_CODE_LENGTH && CODE.matcher(code).matches();
    }
}
