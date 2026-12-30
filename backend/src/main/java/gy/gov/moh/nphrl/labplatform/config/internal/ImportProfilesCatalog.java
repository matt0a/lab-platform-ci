package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.config.internal.ImportProfileReader.ProfileFile;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The config module's {@link ImportProfiles} (main-application plan 5c (a), (c), S5.4): the profiles {@link ConfigLoader}
 * read and checked at start ({@link ImportProfileReader}), with the department and test ids it resolved, installed
 * before the server accepts requests. Held in memory: a lookup reads no database and needs no scope. Until the first
 * install it offers nothing.
 */
@Component
class ImportProfilesCatalog implements ImportProfiles {

    private volatile Installed installed = new Installed(Map.of(), Map.of(), List.of(), Map.of());

    /**
     * Installs the checked profiles with the resolved ids; replaces what was installed before.
     *
     * @param config the department files the profiles were checked against (for the retired flags)
     * @param departmentIds department code to its id
     * @param testIds {@code <department code>/<test code>} to the test's id, for every configured test
     */
    void install(
            List<ProfileFile> profiles,
            ConfigFiles config,
            Map<String, UUID> departmentIds,
            Map<String, UUID> testIds) {
        Map<String, ImportProfile> current = new HashMap<>();
        List<ImportProfile> all = new ArrayList<>();
        for (ProfileFile file : profiles) {
            String key = key(file.departmentCode(), file.testCode());
            ImportProfile profile = new ImportProfile(
                    file.departmentCode(),
                    Objects.requireNonNull(departmentIds.get(file.departmentCode()), "department id"),
                    file.testCode(),
                    Objects.requireNonNull(testIds.get(key), "test id"),
                    file.version(),
                    file.formVersion(),
                    file.fileKind(),
                    file.columns());
            all.add(profile);
            current.merge(key, profile, (a, b) -> a.version() >= b.version() ? a : b);
        }
        Map<String, Boolean> retired = new HashMap<>();
        config.departments()
                .forEach(department -> department
                        .tests()
                        .forEach(test -> retired.put(key(department.code(), test.code()), test.retired())));
        all.sort(Comparator.comparing(ImportProfile::departmentCode)
                .thenComparing(ImportProfile::testCode)
                .thenComparingInt(ImportProfile::version));
        this.installed =
                new Installed(Map.copyOf(current), Map.copyOf(retired), List.copyOf(all), Map.copyOf(departmentIds));
    }

    @Override
    public Lookup find(String departmentCode, String testCode) {
        if (departmentCode == null || testCode == null) {
            return Lookup.of(Availability.NOT_OFFERED);
        }
        Installed now = installed;
        String key = key(departmentCode, testCode);
        if (Boolean.TRUE.equals(now.retired().get(key))) {
            return Lookup.of(Availability.TEST_RETIRED);
        }
        ImportProfile profile = now.current().get(key);
        return profile == null ? Lookup.of(Availability.NOT_OFFERED) : Lookup.offered(profile);
    }

    @Override
    public List<ImportProfile> all() {
        return installed.all();
    }

    @Override
    public Optional<UUID> departmentIdOf(String departmentCode) {
        return departmentCode == null
                ? Optional.empty()
                : Optional.ofNullable(installed.departmentIds().get(departmentCode));
    }

    private static String key(String departmentCode, String testCode) {
        return departmentCode + "/" + testCode;
    }

    /**
     * What is installed: the current profile of each test, each configured test's retired flag, every version, and
     * every configured department's id (Erratum 4 to section 5c, E93 New (1), point 1).
     */
    private record Installed(
            Map<String, ImportProfile> current,
            Map<String, Boolean> retired,
            List<ImportProfile> all,
            Map<String, UUID> departmentIds) {}
}
