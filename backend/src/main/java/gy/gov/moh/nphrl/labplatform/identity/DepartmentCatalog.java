package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The departments that exist and which of them are restricted (plan S3b.1, D54), as an {@link AccessContext} needs
 * them to decide what an all-departments grant covers. Built from the {@code department} table through
 * {@link DepartmentDirectory}; carries no names and no department data.
 *
 * @param departments every department id
 * @param restricted the ids of the restricted departments (a subset of {@code departments})
 */
public record DepartmentCatalog(Set<UUID> departments, Set<UUID> restricted) {

    /** No department at all. */
    public static final DepartmentCatalog EMPTY = new DepartmentCatalog(Set.of(), Set.of());

    public DepartmentCatalog {
        departments = Set.copyOf(departments);
        restricted = Set.copyOf(restricted);
        if (!departments.containsAll(restricted)) {
            throw new IllegalArgumentException("A restricted department must be one of the departments.");
        }
    }

    /** The catalog of {@code departments} as listed by the directory. */
    public static DepartmentCatalog of(Collection<DepartmentDirectory.Department> departments) {
        Set<UUID> all = new HashSet<>();
        Set<UUID> restricted = new HashSet<>();
        for (DepartmentDirectory.Department department : departments) {
            all.add(department.id());
            if (department.restricted()) {
                restricted.add(department.id());
            }
        }
        return new DepartmentCatalog(all, restricted);
    }

    /** Departments none of which is restricted (tests and tools). */
    public static DepartmentCatalog unrestricted(Collection<UUID> departments) {
        return new DepartmentCatalog(Set.copyOf(departments), Set.of());
    }

    /** True if {@code departmentId} is a known department that is not restricted. */
    public boolean isUnrestricted(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return departments.contains(departmentId) && !restricted.contains(departmentId);
    }

    /** True if {@code departmentId} is a known, restricted department. */
    public boolean isRestricted(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return restricted.contains(departmentId);
    }

    @Override
    public String toString() {
        return "DepartmentCatalog[departments=" + departments.size() + ", restricted=" + restricted.size() + "]";
    }
}
