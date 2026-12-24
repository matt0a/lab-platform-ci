package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The facilities that send samples to NPHRL (plan S3b.2), and which departments require one at registration. Part of
 * the config module's public API: the {@code facility} table is reference data loaded from {@code facilities.json} at
 * startup, and a department's {@code facilityRequired} flag comes from its config file.
 *
 * <p>Facilities are not department-owned and hold no patient data: any signed-in caller may read them. A facility is
 * never deleted; an inactive one is no longer offered at registration but stays on the samples that name it.
 */
public interface Facilities {

    /**
     * Code prefix reserved for the made-up facilities the synthetic seed creates for its planted demo stories (D66,
     * {@code facility.is_synthetic}, dev, demo and ci databases only). {@code facilities.json} may never use it.
     */
    String SYNTHETIC_CODE_PREFIX = "DEMO-";

    /**
     * The facilities ordered by name.
     *
     * @param includeInactive true to include the facilities no longer offered (to display older samples)
     */
    List<Facility> list(boolean includeInactive);

    /** The facility with this code, active or not; empty for an unknown or malformed code. */
    Optional<Facility> findByCode(String code);

    /** The facility with this id, active or not. */
    Optional<Facility> findById(UUID id);

    /**
     * Whether a sample registered in the department must name a facility ({@code facilityRequired} in its config
     * file); false for a department without a config file.
     *
     * @throws IllegalStateException before the configuration is loaded
     */
    boolean requiredFor(String departmentCode);

    /**
     * One facility.
     *
     * @param code stable upper-case code, e.g. {@code NARH}; what clients send
     * @param name display name (an institution)
     * @param region Guyana administrative region, 1-10
     * @param active true if offered at registration
     */
    record Facility(UUID id, String code, String name, int region, boolean active) {}
}
