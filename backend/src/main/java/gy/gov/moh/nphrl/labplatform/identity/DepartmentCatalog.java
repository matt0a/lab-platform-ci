package gy.gov.moh.nphrl.labplatform.identity;

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The departments that exist, which of them are restricted (plan S3b.1, D54), which are sealed (main-application
 * plan M3.6) and in which the identified view is switched on (main-application plan M3.8, D139), as an
 * {@link AccessContext} needs them to decide what a grant covers. Built from the {@code department} table through
 * {@link DepartmentDirectory}; carries no names and no department data.
 *
 * @param departments every department id
 * @param restricted the ids of the restricted departments (a subset of {@code departments})
 * @param sealed the ids of the sealed departments (a subset of {@code restricted}, as the CHECK of migration
 *     add_department_sealed requires)
 * @param identifiedView the ids of the departments with the identified view switched on (a subset of
 *     {@code departments})
 */
public record DepartmentCatalog(
        Set<UUID> departments, Set<UUID> restricted, Set<UUID> sealed, Set<UUID> identifiedView) {

    /** No department at all. */
    public static final DepartmentCatalog EMPTY = new DepartmentCatalog(Set.of(), Set.of(), Set.of());

    public DepartmentCatalog {
        departments = Set.copyOf(departments);
        restricted = Set.copyOf(restricted);
        sealed = Set.copyOf(sealed);
        identifiedView = Set.copyOf(identifiedView);
        if (!departments.containsAll(restricted)) {
            throw new IllegalArgumentException("A restricted department must be one of the departments.");
        }
        if (!restricted.containsAll(sealed)) {
            throw new IllegalArgumentException("A sealed department must be a restricted department.");
        }
        if (!departments.containsAll(identifiedView)) {
            throw new IllegalArgumentException("A department with the identified view must be one of the departments.");
        }
    }

    /** A catalog without the identified view anywhere (tests and tools; every shipped configuration today). */
    public DepartmentCatalog(Set<UUID> departments, Set<UUID> restricted, Set<UUID> sealed) {
        this(departments, restricted, sealed, Set.of());
    }

    /** A catalog without sealed departments (tests and tools; what every shipped configuration gives today). */
    public DepartmentCatalog(Set<UUID> departments, Set<UUID> restricted) {
        this(departments, restricted, Set.of());
    }

    /** The catalog of {@code departments} as listed by the directory. */
    public static DepartmentCatalog of(Collection<DepartmentDirectory.Department> departments) {
        Set<UUID> all = new HashSet<>();
        Set<UUID> restricted = new HashSet<>();
        Set<UUID> sealed = new HashSet<>();
        Set<UUID> identifiedView = new HashSet<>();
        for (DepartmentDirectory.Department department : departments) {
            all.add(department.id());
            if (department.restricted()) {
                restricted.add(department.id());
            }
            if (department.sealed()) {
                sealed.add(department.id());
            }
            if (department.identifiedView()) {
                identifiedView.add(department.id());
            }
        }
        return new DepartmentCatalog(all, restricted, sealed, identifiedView);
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

    /**
     * True if {@code departmentId} is a sealed department, or one this catalog does not know (main-application plan
     * M3.6: a department missing from the catalog counts as sealed, so no all-departments grant covers it).
     */
    public boolean isSealed(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return !departments.contains(departmentId) || sealed.contains(departmentId);
    }

    /**
     * True only if {@code departmentId} is a known department with the identified view switched on (main-application
     * plan M3.8). A department this catalog does not know has it off (fail closed).
     */
    public boolean hasIdentifiedView(UUID departmentId) {
        Objects.requireNonNull(departmentId, "departmentId");
        return departments.contains(departmentId) && identifiedView.contains(departmentId);
    }

    @Override
    public String toString() {
        // Deliberately silent about the identified view (main-application plan M3.8): nothing printed says whether any
        // department has it switched on.
        return "DepartmentCatalog[departments=" + departments.size() + ", restricted=" + restricted.size() + ", sealed="
                + sealed.size() + "]";
    }
}
