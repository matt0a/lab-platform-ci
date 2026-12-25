package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.UUID;

/**
 * Fixed ids of the roles seeded by {@code V4__seed_reference_data.sql}, for the user seeder (S1.5) and tests.
 * Permission ids are 01900000-0000-7000-8000-0000000002NN in V4; code refers to permissions by name.
 */
public final class SeededRoles {

    public static final UUID ADMIN_ID = UUID.fromString("01900000-0000-7000-8000-000000000301");
    public static final UUID DIRECTOR_ID = UUID.fromString("01900000-0000-7000-8000-000000000302");
    public static final UUID LAB_HEAD_ID = UUID.fromString("01900000-0000-7000-8000-000000000303");
    public static final UUID DATA_ENTRY_ID = UUID.fromString("01900000-0000-7000-8000-000000000304");

    private SeededRoles() {}
}
