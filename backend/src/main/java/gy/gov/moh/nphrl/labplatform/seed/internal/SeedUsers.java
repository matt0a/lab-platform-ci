package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Which seeded login is recorded as having entered each department's seeded data: the department's data-entry role
 * ({@code haemchem.entry}, {@code serology.entry}, {@code micro.entry}). These logins are created at startup by the identity module's
 * dev user seeder (dev, demo and ci profiles), which runs before the seed.
 */
final class SeedUsers {

    static final Map<UUID, String> DATA_ENTRY = Map.of(
            SeededDepartments.HAEM_CHEM_ID, "haemchem.entry",
            SeededDepartments.SEROLOGY_ID, "serology.entry",
            SeededDepartments.MICRO_ID, "micro.entry");

    /** The lab-head logins, who record the seed's corrective actions (plan S2.6b). */
    static final Map<UUID, String> LAB_HEAD = Map.of(
            SeededDepartments.HAEM_CHEM_ID, "haemchem.head",
            SeededDepartments.SEROLOGY_ID, "serology.head");

    private SeedUsers() {}

    /**
     * @return department id → user id of its lab-head login (a missing login is left out)
     */
    static Map<UUID, UUID> labHeads(SeedJdbc jdbc) {
        Map<String, UUID> ids = jdbc.userIds(LAB_HEAD.values());
        Map<UUID, UUID> byDepartment = new HashMap<>();
        LAB_HEAD.forEach((department, username) -> {
            UUID user = ids.get(username);
            if (user != null) {
                byDepartment.put(department, user);
            }
        });
        return byDepartment;
    }

    /**
     * @return department id → user id of its data-entry login
     * @throws IllegalStateException if a login is missing
     */
    static Map<UUID, UUID> dataEntryUsers(SeedJdbc jdbc) {
        Map<String, UUID> ids = jdbc.userIds(DATA_ENTRY.values());
        Map<UUID, UUID> byDepartment = new HashMap<>();
        DATA_ENTRY.forEach((department, username) -> {
            UUID user = ids.get(username);
            if (user == null) {
                throw new IllegalStateException("The seeded data-entry logins are missing. They are created at startup"
                        + " in the dev, demo and ci profiles (SEED_USER_PASSWORD in .env).");
            }
            byDepartment.put(department, user);
        });
        return byDepartment;
    }
}
