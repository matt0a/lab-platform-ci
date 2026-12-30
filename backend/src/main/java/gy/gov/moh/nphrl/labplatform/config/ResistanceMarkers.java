package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Objects;

/**
 * The resistance markers as the current markers release gives them (main-application plan, stage 6, 5e (c); step
 * M6.4): the {@code resistance_marker} rows and the current release's {@code resistance_marker_group} membership rows,
 * which the startup config loader keeps in step with the releases of {@code config/reference/markers.json}. Part of the
 * config module's public API.
 *
 * <p>A marker names a kind of resistance by its code, its standard name or the culture form's label (D51, D73, D75);
 * nothing here names an antibiotic as a choice, ranks antibiotics or gives advice. Reference data, not
 * department-owned, and no patient data. Answers come from the database (5e (d)), so only a committed load changes
 * them. Which organism groups a marker applies to is <b>the current release's set</b>: a later release that removes an
 * eligibility removes it from the answer, and the earlier release's rows stay as they were.
 *
 * <p>Call inside a transaction or not at all: the implementation opens its own read-only one.
 */
public interface ResistanceMarkers {

    /**
     * Every marker, active and retired, ordered by code, each with the organism groups it applies to in the current
     * markers release; empty before any markers release is stored.
     */
    List<Marker> list();

    /**
     * The organism group codes the marker applies to in the current markers release, ordered by code; empty for an
     * unknown code, a marker that applies to no group, or before any markers release is stored.
     */
    List<String> eligibleGroups(String markerCode);

    /**
     * One resistance marker.
     *
     * @param code stable code, e.g. {@code CRE} (the code {@code result_isolate.phenotypes} stores)
     * @param label the culture form's label, e.g. "CRE (carbapenemase or carbapenem resistance)"
     * @param standardName the phenotype's standard name, e.g. "Carbapenem-resistant Enterobacterales"
     * @param active false once a release has retired it
     * @param eligibleGroups the organism group codes it applies to in the current release, ordered by code
     */
    record Marker(String code, String label, String standardName, boolean active, List<String> eligibleGroups) {

        public Marker {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(standardName, "standardName");
            eligibleGroups = List.copyOf(eligibleGroups);
        }
    }
}
