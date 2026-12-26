package gy.gov.moh.nphrl.labplatform.identity;

import java.util.List;
import java.util.UUID;

/**
 * Read-only list of laboratory departments, as needed by the identity module ({@code GET /api/v1/me}, the dev
 * user seeder, and the {@link DepartmentCatalog} every access context is built with).
 *
 * <p>Implemented by the {@code config} module, which owns the {@code department} table. The interface lives here
 * (dependency inversion) so that {@code identity} never depends on {@code config}: {@code config} and the other
 * modules depend on {@code identity} for the access context, and Spring Modulith forbids cycles.
 */
public interface DepartmentDirectory {

    /** All departments, ordered by code. */
    List<Department> findAll();

    /**
     * One department.
     *
     * @param id {@code department.id}
     * @param code stable code, e.g. {@code haem-chem}
     * @param name display name, e.g. {@code Haematology/Chemistry}
     * @param restricted true for a restricted department (S3b.1, D54): all-departments grants cover it only with
     *     {@link Permission#RESTRICTED_DEPARTMENT_ACCESS}
     * @param sealed true for a sealed department (main-application plan M3.6, migration add_department_sealed):
     *     always also restricted; no all-departments grant covers it, only department grants in it do
     * @param identifiedView true where the identified view is switched on (main-application plan M3.8, migration
     *     add_department_identified_view, D139): {@link Permission#IDENTIFIED_VIEW} is effective only through a
     *     department grant in such a department
     */
    record Department(UUID id, String code, String name, boolean restricted, boolean sealed, boolean identifiedView) {

        /** A department with the identified view off (every shipped one; tests and tools). */
        public Department(UUID id, String code, String name, boolean restricted, boolean sealed) {
            this(id, code, name, restricted, sealed, false);
        }
    }
}
