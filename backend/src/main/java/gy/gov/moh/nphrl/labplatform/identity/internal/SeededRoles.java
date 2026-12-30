package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.UUID;

/**
 * Fixed ids of the roles seeded by {@code V4__seed_reference_data.sql} and (Senior scientist, Viewer; main-application
 * plan M3.4) the identity stage's migration {@code add_permissions_and_roles_for_identity_stage} and (Quality
 * assurance; M3.4b) {@code add_quality_assurance_role}, for the user seeder
 * (S1.5) and tests. Permission ids are 01900000-0000-7000-8000-0000000002NN in V4, V24 and that migration; code refers
 * to permissions by name.
 */
public final class SeededRoles {

    public static final UUID ADMIN_ID = UUID.fromString("01900000-0000-7000-8000-000000000301");
    public static final UUID DIRECTOR_ID = UUID.fromString("01900000-0000-7000-8000-000000000302");
    public static final UUID LAB_HEAD_ID = UUID.fromString("01900000-0000-7000-8000-000000000303");
    public static final UUID DATA_ENTRY_ID = UUID.fromString("01900000-0000-7000-8000-000000000304");
    public static final UUID SENIOR_SCIENTIST_ID = UUID.fromString("01900000-0000-7000-8000-000000000305");
    public static final UUID VIEWER_ID = UUID.fromString("01900000-0000-7000-8000-000000000306");

    /** Quality assurance (main-application plan M3.4b, D324; migration {@code add_quality_assurance_role}). */
    public static final UUID QUALITY_ASSURANCE_ID = UUID.fromString("01900000-0000-7000-8000-000000000307");

    private SeededRoles() {}
}
