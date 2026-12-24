package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The antibiotic reference list (plan S3b.13): each antibiotic's code, reference name and WHO AWaRe group, and the
 * AWaRe edition the groups come from. Part of the config module's public API; the {@code antibiotic} table (V32) is
 * reference data loaded from {@code antibiotics.json} at startup.
 *
 * <p>Plain reference data (D51, D71, D75): which antibiotics an organism group is tested against lives in the culture
 * form version ({@link IsolateVocabularies}), never here. The list's order is the file's fixed order by class; it never
 * depends on any figure. Antibiotics are not department-owned and hold no patient data.
 */
public interface Antibiotics {

    /**
     * Every antibiotic of the list, active or not (older form versions and their results may name an inactive one), in
     * the fixed order of {@code antibiotics.json}.
     *
     * @throws IllegalStateException before the configuration is loaded
     */
    List<Antibiotic> list();

    /**
     * The antibiotic with this code, active or not; empty for an unknown code.
     *
     * @throws IllegalStateException before the configuration is loaded
     */
    Optional<Antibiotic> find(String code);

    /**
     * The WHO AWaRe edition the groups come from, e.g. {@code WHO AWaRe classification, 2025}.
     *
     * @throws IllegalStateException before the configuration is loaded
     */
    String awareEdition();

    /**
     * One antibiotic of the reference list.
     *
     * @param code stable code (the WHONET code), e.g. {@code CIP}
     * @param name reference name, e.g. {@code Ciprofloxacin}
     * @param awareGroup the WHO AWaRe group, {@code ACCESS}, {@code WATCH} or {@code RESERVE}; a plain label
     * @param active true if the current culture form version may use it; an inactive one stays on the list, because
     *     older form versions and their results may name it
     */
    record Antibiotic(String code, String name, String awareGroup, boolean active) {

        public Antibiotic {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(awareGroup, "awareGroup");
        }
    }
}
