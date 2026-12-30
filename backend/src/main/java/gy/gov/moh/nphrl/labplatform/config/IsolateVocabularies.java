package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The organism list of every test with isolates (a configured {@code isolatesField}, plan S3b.4), read from the form
 * schema's own hints: each organism's group ({@code x-enum-groups}) and the groups each resistance phenotype applies to
 * ({@code x-eligible-groups}). Part of the config module's public API, for the AMR metrics (plan S3b.7), so organism
 * groups and eligibility live only in the versioned form, never in code. From S3b.13 a version may also carry the
 * antibiotic panels of its susceptibility results ({@link AntibioticPanels}): which antibiotics each organism group is
 * tested against, in a fixed order that never depends on any figure.
 *
 * <p>Every stored version of the form is answered, not only the current one: a result keeps the version it was entered
 * on, and its isolates are judged by that version's list. Published versions never change (checksum-checked at
 * startup), so a parsed version never goes stale.
 *
 * <p>Call inside the caller's transaction, after the caller has established that its scope may use the department
 * (the reads are department-filtered).
 */
public interface IsolateVocabularies {

    /**
     * The department's configured tests that map an {@code isolatesField}, ordered by code, each with every stored
     * version of its form; empty when the scope cannot see the department or no test has isolates.
     *
     * @throws IllegalStateException with no access scope (fail closed), outside a transaction, or before the
     *     configuration is loaded
     */
    List<IsolateTest> forDepartment(UUID departmentId);

    /**
     * A test with isolates and the vocabulary of each stored version of its form.
     *
     * @param versions vocabulary by form schema id ({@code result.form_schema_id})
     */
    record IsolateTest(UUID testDefinitionId, String testCode, Map<UUID, Vocabulary> versions) {

        public IsolateTest {
            Objects.requireNonNull(testDefinitionId, "testDefinitionId");
            Objects.requireNonNull(testCode, "testCode");
            versions = Map.copyOf(versions);
        }
    }

    /**
     * The isolate vocabulary of one form version.
     *
     * @param organisms the organism list in the form's order, each with its label and group
     * @param eligibleGroups each phenotype code to the organism groups it applies to ({@code x-eligible-groups})
     * @param antibioticPanels the antibiotic panels of the version's susceptibility results (S3b.13);
     *     {@link AntibioticPanels#NONE} for a version without them
     */
    record Vocabulary(
            UUID formSchemaId,
            int version,
            List<Organism> organisms,
            Map<String, Set<String>> eligibleGroups,
            AntibioticPanels antibioticPanels) {

        public Vocabulary {
            Objects.requireNonNull(formSchemaId, "formSchemaId");
            organisms = List.copyOf(organisms);
            eligibleGroups = eligibleGroups.entrySet().stream()
                    .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> Set.copyOf(entry.getValue())));
            Objects.requireNonNull(antibioticPanels, "antibioticPanels");
        }

        /** The panel of the organism's group, if the organism is on this version's list and its group has one. */
        public Optional<Panel> panelFor(String organismCode) {
            return organism(organismCode).flatMap(organism -> antibioticPanels.panel(organism.group()));
        }

        /**
         * Whether {@code antibiotic} is reported for {@code organismCode} in this version: on its group's panel and not
         * excluded for the organism. False for an unknown organism or antibiotic, and for an organism without a panel.
         */
        public boolean onPanel(String organismCode, String antibiotic) {
            return panelFor(organismCode)
                    .map(panel -> panel.antibiotics().contains(antibiotic)
                            && !antibioticPanels.excluded(organismCode, antibiotic))
                    .orElse(false);
        }

        /** The organism with this code, if it is on this version's list. */
        public Optional<Organism> organism(String code) {
            return organisms.stream()
                    .filter(organism -> organism.code().equals(code))
                    .findFirst();
        }

        /**
         * Whether {@code phenotype} applies to {@code organismCode} in this version: the organism is on the list and its
         * group is one of the phenotype's eligible groups. False for an unknown organism or phenotype.
         */
        public boolean eligible(String organismCode, String phenotype) {
            Set<String> groups = eligibleGroups.getOrDefault(phenotype, Set.of());
            return organism(organismCode)
                    .map(organism -> groups.contains(organism.group()))
                    .orElse(false);
        }
    }

    /**
     * The antibiotic panels of a form version's susceptibility results (S3b.13): the hints of its {@code susceptibility}
     * object, which the config loader checked against the antibiotic list and the form's own rules at startup. Plain
     * reference data: the panels' order is the form's, by class, never by any figure.
     *
     * @param panels each organism group's panel, in the form's order ({@code x-panels})
     * @param exclusions organism code to the antibiotic codes of its group's panel not reported for it
     *     ({@code x-panel-exclusions})
     * @param urineOnly antibiotic codes recorded for urine isolates only, in the form's order ({@code x-urine-only})
     * @param breakpoints the breakpoint edition the results were read with ({@code x-breakpoints}); null without
     *     panels
     * @param illustrative true while the form marks its panel as invented ({@code x-illustrative-panel})
     */
    record AntibioticPanels(
            List<Panel> panels,
            Map<String, List<String>> exclusions,
            List<String> urineOnly,
            String breakpoints,
            boolean illustrative) {

        /** A form version without susceptibility results. */
        public static final AntibioticPanels NONE = new AntibioticPanels(List.of(), Map.of(), List.of(), null, false);

        public AntibioticPanels {
            panels = List.copyOf(panels);
            exclusions = exclusions.entrySet().stream()
                    .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
            urineOnly = List.copyOf(urineOnly);
        }

        /** The panel of this organism group, if it has one. */
        public Optional<Panel> panel(String group) {
            return panels.stream().filter(panel -> panel.group().equals(group)).findFirst();
        }

        /** Whether {@code antibiotic} is excluded for {@code organismCode} (not reported for it). */
        public boolean excluded(String organismCode, String antibiotic) {
            return exclusions.getOrDefault(organismCode, List.of()).contains(antibiotic);
        }

        /** Whether {@code antibiotic} is recorded for urine isolates only. */
        public boolean isUrineOnly(String antibiotic) {
            return urineOnly.contains(antibiotic);
        }
    }

    /**
     * One organism group's antibiotic panel.
     *
     * @param group the organism group code ({@code x-enum-groups}), e.g. {@code ENTEROBACTERALES}
     * @param label the caption as runs of text, each saying whether it is set in italics
     * @param antibiotics the antibiotic codes, in the form's fixed order
     */
    record Panel(String group, List<LabelRun> label, List<String> antibiotics) {

        public Panel {
            Objects.requireNonNull(group, "group");
            label = List.copyOf(label);
            antibiotics = List.copyOf(antibiotics);
        }

        /** The caption's runs joined, for messages and accessible names. */
        public String labelText() {
            return label.stream().map(LabelRun::text).collect(Collectors.joining());
        }
    }

    /**
     * One run of a panel caption: its text and whether it is set in italics (organism names are).
     */
    record LabelRun(String text, boolean italic) {

        public LabelRun {
            Objects.requireNonNull(text, "text");
        }
    }

    /**
     * One organism of a form version's list.
     *
     * @param code stable code, e.g. {@code KLEBSIELLA_PNEUMONIAE} ({@code result_isolate.organism_code})
     * @param label display name ({@code x-enum-labels}), e.g. {@code Klebsiella pneumoniae}
     * @param group organism group ({@code x-enum-groups}), e.g. {@code ENTEROBACTERALES}
     */
    record Organism(String code, String label, String group) {

        public Organism {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(group, "group");
        }
    }
}
