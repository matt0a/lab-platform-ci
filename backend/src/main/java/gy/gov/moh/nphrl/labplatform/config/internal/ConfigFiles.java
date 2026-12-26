package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ApprovingRole;
import gy.gov.moh.nphrl.labplatform.config.DepartmentDashboards.Dashboard;
import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.time.LocalDate;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;

/**
 * The department configuration as read and validated from the files (department-config skill), before it is
 * written to the database. Immutable; the JSON nodes must not be modified.
 *
 * @param departments one per {@code departments/<code>.json}, ordered by code
 * @param facilities the facility list of {@code facilities.json} (S3b.2), in file order
 * @param antibiotics the antibiotic reference list of {@code antibiotics.json} (S3b.13)
 * @param releases the parsed releases of every kind the loader reads as releases (main-application plan, stage 6,
 *     5e (a) step 1; M6.1), by kind, each list in ascending release number from 1 with no gap, the current file last;
 *     a kind with no file has an empty list, a kind not yet read as releases has no entry
 */
record ConfigFiles(
        List<DepartmentFile> departments,
        List<FacilityFile> facilities,
        AntibioticListFile antibiotics,
        Map<ReferenceKind, List<ReleaseFile>> releases) {

    ConfigFiles {
        departments = List.copyOf(departments);
        facilities = List.copyOf(facilities);
        Objects.requireNonNull(antibiotics, "antibiotics");
        // EnumMap's copy constructor refuses an empty map that is not an EnumMap, so copy entry by entry.
        EnumMap<ReferenceKind, List<ReleaseFile>> copy = new EnumMap<>(ReferenceKind.class);
        releases.forEach((kind, files) -> copy.put(kind, List.copyOf(files)));
        releases = Collections.unmodifiableMap(copy);
    }

    Optional<DepartmentFile> department(String code) {
        return departments.stream().filter(d -> d.code().equals(code)).findFirst();
    }

    /** The parsed releases of {@code kind}, oldest first; empty for a kind with no file or not read as releases. */
    List<ReleaseFile> releases(ReferenceKind kind) {
        return releases.getOrDefault(kind, List.of());
    }

    /** Number of tests over all departments. */
    int testCount() {
        return departments.stream().mapToInt(d -> d.tests().size()).sum();
    }

    /**
     * One department file.
     *
     * @param restricted the required {@code restricted} flag (S3b.1): all-departments grants cover a restricted
     *     department only with {@code RESTRICTED_DEPARTMENT_ACCESS}
     * @param sealed the required {@code sealed} flag (main-application plan M3.6): no all-departments grant covers a
     *     sealed department; only with {@code restricted} (the reader refuses it otherwise)
     * @param identifiedView the required {@code identifiedView} flag (main-application plan M3.8, D139): the identified
     *     view is effective only through a department grant in a department that sets it
     * @param tests in file order
     * @param qc the {@code qc.tests} entries in file order (empty if the file has no QC section)
     * @param hubPanel the optional {@code hubPanel} flag (S3b.2, default true): false leaves the department off the
     *     Director hub (Microbiology had it until S3b.10 gave it an AMR panel)
     * @param facilityRequired the optional {@code facilityRequired} flag (S3b.2, default false): true means every
     *     sample registered in the department names an active facility
     * @param dashboard the {@code dashboard} section ({@link Dashboard#EMPTY} if the file has none)
     */
    record DepartmentFile(
            String code,
            String name,
            Sensitivity sensitivity,
            boolean restricted,
            boolean sealed,
            boolean identifiedView,
            boolean hubPanel,
            boolean facilityRequired,
            List<TestFile> tests,
            List<QcTestFile> qc,
            Dashboard dashboard) {

        DepartmentFile {
            tests = List.copyOf(tests);
            qc = List.copyOf(qc);
            Objects.requireNonNull(dashboard, "dashboard");
        }

        Optional<TestFile> test(String testCode) {
            return tests.stream().filter(t -> t.code().equals(testCode)).findFirst();
        }
    }

    /**
     * One test entry of a department file, with every form schema version found on disk for it.
     *
     * @param retired the optional {@code retired} flag (S2.15, default false): a retired test keeps its row, forms and
     *     positivity rule for its stored results, but is not offered for new results or QC runs
     * @param valueField schema field mapped to {@code result.value_numeric}; null if none
     * @param interpretationField schema field mapped to {@code result.interpretation}; null for numeric tests
     * @param isolatesField schema field (a repeatable group of isolates) copied to {@code result_isolate} rows
     *     (S3b.4); null if none
     * @param positiveValues interpretation codes counted as positive (qualitative tests)
     * @param excludeFromPositivityDenominator interpretation codes left out of the positivity denominator
     * @param currentVersion the version the department file references: new results are entered on it
     * @param versions every version on disk, by version number (the current one is the highest)
     */
    record TestFile(
            String code,
            String name,
            boolean retired,
            ResultType resultType,
            String valueField,
            String interpretationField,
            String isolatesField,
            List<String> positiveValues,
            List<String> excludeFromPositivityDenominator,
            int currentVersion,
            SortedMap<Integer, FormVersion> versions) {

        TestFile {
            positiveValues = List.copyOf(positiveValues);
            excludeFromPositivityDenominator = List.copyOf(excludeFromPositivityDenominator);
            versions = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(versions));
            Objects.requireNonNull(versions.get(currentVersion), "current version");
        }

        FormVersion current() {
            return versions.get(currentVersion);
        }
    }

    /**
     * One published form schema version: {@code forms/<dept>/<test>.v<N>.schema.json} and {@code .ui.json}.
     *
     * @param checksum lowercase hex SHA-256 of the canonical JSON of {@code {"schema": ..., "ui": ...}}
     * @param unit {@code x-unit} of the value field (numeric tests only, else null)
     * @param displayDecimals {@code x-decimals} of the value field (numeric tests only, else null)
     * @param ranges reference and critical ranges of the value field ({@link NumericRanges#NONE} if none)
     * @param plausibleRange the value field's {@code minimum} and {@code maximum} (S2.16, both bounds included); null
     *     when the test has no value field or the field lacks either keyword
     */
    record FormVersion(
            int version,
            JsonNode schema,
            JsonNode ui,
            String checksum,
            String unit,
            Integer displayDecimals,
            NumericRanges ranges,
            NumericRanges.Range plausibleRange) {}

    /**
     * One {@code qc.tests} entry of a department file (department-config skill): control levels with target mean
     * and SD for a numeric test, kit controls with their expected reading for a qualitative test, or limit controls
     * with a fixed kit limit for a qualitative test whose value field is a number (S3.13 U4a, D107). Exactly one of the
     * three lists is non-empty.
     *
     * @param test code of a test of the same department file
     * @param levels numeric control levels, ordered by level; empty for a qualitative test
     * @param kitControls kit controls in file order; empty for a numeric test and for limit controls
     * @param limitControls limit controls, ordered by level; empty unless the entry has {@code limitControls}
     */
    record QcTestFile(
            String test,
            List<QcLevelFile> levels,
            List<KitControlFile> kitControls,
            List<LimitControlFile> limitControls) {

        QcTestFile {
            levels = List.copyOf(levels);
            kitControls = List.copyOf(kitControls);
            limitControls = List.copyOf(limitControls);
        }
    }

    /**
     * One numeric control level: the lot currently in use and its target values, in the test's unit.
     *
     * @param sd target standard deviation, greater than 0
     */
    record QcLevelFile(int level, String lot, java.math.BigDecimal mean, java.math.BigDecimal sd) {}

    /**
     * One kit control of a qualitative test.
     *
     * @param expected the interpretation code the control must read, e.g. {@code POS}
     */
    record KitControlFile(String name, String expected) {}

    /**
     * One limit control of a qualitative test (S3.13 U4a, D107): exactly one of {@code below} or {@code above} in the
     * file, read as {@code side} and {@code limit}.
     *
     * @param lot the kit lot; the same lot may serve every level
     * @param limit strictly inside the value field's plausible range, with no more decimals than its {@code x-decimals}
     */
    record LimitControlFile(
            int level, String name, String lot, QcConfigDirectory.Side side, java.math.BigDecimal limit) {}

    /**
     * One entry of {@code facilities.json} (S3b.2): a facility that sends samples. Reference data, not department-owned.
     *
     * @param code stable upper-case code, unique in the file, e.g. {@code NARH}
     * @param name display name, unique in the file
     * @param region Guyana administrative region, 1-10
     * @param active true if offered at registration
     */
    record FacilityFile(String code, String name, int region, boolean active) {}

    /**
     * {@code antibiotics.json} (S3b.13): the antibiotic reference list. Reference data, not department-owned.
     *
     * @param awareEdition the WHO AWaRe edition the groups come from, e.g. {@code WHO AWaRe classification, 2025}
     * @param antibiotics in file order, the fixed reference order (by class; never by any figure)
     */
    record AntibioticListFile(String awareEdition, List<AntibioticFile> antibiotics) {

        AntibioticListFile {
            Objects.requireNonNull(awareEdition, "awareEdition");
            antibiotics = List.copyOf(antibiotics);
        }

        /** The antibiotic with this code, active or not. */
        Optional<AntibioticFile> find(String code) {
            return antibiotics.stream().filter(a -> a.code().equals(code)).findFirst();
        }
    }

    /**
     * One entry of {@code antibiotics.json} (S3b.13).
     *
     * @param code stable upper-case code (the WHONET code), unique in the file, e.g. {@code CIP}
     * @param name reference name, unique in the file, e.g. {@code Ciprofloxacin}
     * @param awareGroup the WHO AWaRe group: {@code ACCESS}, {@code WATCH} or {@code RESERVE}
     * @param active true if the current culture form version may use it
     */
    record AntibioticFile(String code, String name, String awareGroup, boolean active) {}

    /**
     * One release file of a reference kind, current or history, as {@link ReferenceReleaseReader} read and checked it
     * (main-application plan, stage 6, 5e (a); M6.1).
     *
     * @param number the release number (the file's {@code x-release.number}; for a history copy also its name's)
     * @param path the file's path below the configuration location, for messages
     * @param content the whole file, header included (stored as the release's content); must not be modified
     * @param checksum lower-case hexadecimal SHA-256 of the file's canonical JSON
     * @param codes the codes of the release's entries in file order (for the "leaves out" check); empty for code maps
     * @param lists every code list the file holds, by target list, each with all its codes, active and retired (the
     *     target of a same-kind reference, M6.4b: every release repeats every code, so the file holds every code ever
     *     listed)
     * @param references the values of each field {@link ReferenceFields} declares for the kind, by row, in file order
     *     (exactly the kind's declared rows; a row with no value in this file maps to an empty list)
     */
    record ReleaseFile(
            ReferenceKind kind,
            int number,
            String path,
            ReleaseHeader header,
            JsonNode content,
            String checksum,
            List<String> codes,
            Map<ReferenceFields.TargetList, Set<String>> lists,
            Map<ReferenceFields.Row, List<String>> references) {

        ReleaseFile {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(header, "header");
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(checksum, "checksum");
            codes = List.copyOf(codes);
            lists = Map.copyOf(lists);
            references = Map.copyOf(references);
        }
    }

    /**
     * A release file's {@code x-release} header (5e (a)).
     *
     * @param approvedByRole the role the header names: the approver when {@code confirmed}, otherwise the list's
     *     source or compiler (a closed list; never a personal name)
     * @param confirmed false for a provisional list
     * @param note at most 500 characters
     */
    record ReleaseHeader(
            int number, ApprovingRole approvedByRole, LocalDate approvedOn, boolean confirmed, String note) {}
}
