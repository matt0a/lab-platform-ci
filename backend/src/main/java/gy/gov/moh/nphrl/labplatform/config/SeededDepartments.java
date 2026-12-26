package gy.gov.moh.nphrl.labplatform.config;

import java.util.UUID;

/**
 * Fixed ids and codes of the departments seeded by {@code V4__seed_reference_data.sql} and
 * {@code V26__add_microbiology_department.sql}. Part of the config
 * module's public API so seeders and tests in other modules can reference them without a lookup.
 */
public final class SeededDepartments {

    public static final UUID HAEM_CHEM_ID = UUID.fromString("01900000-0000-7000-8000-000000000101");
    public static final String HAEM_CHEM_CODE = "haem-chem";

    public static final UUID SEROLOGY_ID = UUID.fromString("01900000-0000-7000-8000-000000000102");
    public static final String SEROLOGY_CODE = "serology";

    /** Microbiology (V26, S3b.2): a restricted department (D54). */
    public static final UUID MICRO_ID = UUID.fromString("01900000-0000-7000-8000-000000000103");

    public static final String MICRO_CODE = "micro";

    private SeededDepartments() {}
}
