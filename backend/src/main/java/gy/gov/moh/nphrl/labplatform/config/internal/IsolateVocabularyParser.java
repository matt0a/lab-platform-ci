package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.AntibioticPanels;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.LabelRun;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Organism;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Panel;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Reads the isolate vocabulary of one form version (plan S3b.7) from the hints the config loader already checked at
 * startup (S3b.4, {@code ConfigFileReader.checkIsolates}): the organism enum with {@code x-enum-labels} and
 * {@code x-enum-groups}, and the phenotype {@code x-eligible-groups}; from S3b.13 also the panel hints of the optional
 * {@code susceptibility} object ({@code ConfigFileReader.checkSusceptibility}). Stateless; a schema without the
 * expected shape is a programming error here (the loader refuses such a version), so it throws.
 */
final class IsolateVocabularyParser {

    private IsolateVocabularyParser() {}

    /**
     * The vocabulary of {@code schema}'s repeatable group {@code isolatesField}.
     *
     * @throws IllegalStateException if the group, its organism enum or a hint is missing
     */
    static Vocabulary parse(UUID formSchemaId, int version, JsonNode schema, String isolatesField) {
        JsonNode entry =
                schema.path("properties").path(isolatesField).path("items").path("properties");
        JsonNode organism = entry.path("organism");
        JsonNode codes = organism.path("enum");
        JsonNode groups = organism.path("x-enum-groups");
        JsonNode labels = organism.path("x-enum-labels");
        JsonNode eligible = entry.path("phenotypes").path("x-eligible-groups");
        if (!codes.isArray() || !groups.isObject() || !eligible.isObject()) {
            throw new IllegalStateException("The form version has no isolate vocabulary.");
        }
        List<Organism> organisms = new ArrayList<>();
        for (JsonNode code : codes) {
            String value = code.asString();
            String group = groups.path(value).asString("");
            if (group.isEmpty()) {
                throw new IllegalStateException("An organism of the form version has no group.");
            }
            organisms.add(new Organism(value, labels.path(value).asString(value), group));
        }
        Map<String, Set<String>> eligibleGroups = new LinkedHashMap<>();
        for (String phenotype : eligible.propertyNames()) {
            Set<String> names = new LinkedHashSet<>();
            eligible.path(phenotype).values().forEach(name -> names.add(name.asString()));
            eligibleGroups.put(phenotype, names);
        }
        JsonNode susceptibility = entry.path("susceptibility");
        AntibioticPanels panels = susceptibility.isMissingNode() ? AntibioticPanels.NONE : panels(susceptibility);
        return new Vocabulary(formSchemaId, version, organisms, eligibleGroups, panels);
    }

    /** The panel hints of a {@code susceptibility} object (S3b.13). */
    private static AntibioticPanels panels(JsonNode susceptibility) {
        JsonNode hints = susceptibility.path("x-panels");
        JsonNode breakpoints = susceptibility.path("x-breakpoints");
        if (!hints.isArray() || !breakpoints.isString()) {
            throw new IllegalStateException("The form version's susceptibility results have no panels.");
        }
        List<Panel> panels = new ArrayList<>();
        for (JsonNode hint : hints) {
            List<LabelRun> label = new ArrayList<>();
            hint.path("label")
                    .values()
                    .forEach(run -> label.add(new LabelRun(
                            run.path("text").asString(), run.path("italic").booleanValue())));
            panels.add(new Panel(hint.path("group").asString(), label, strings(hint.path("antibiotics"))));
        }
        Map<String, List<String>> exclusions = new LinkedHashMap<>();
        susceptibility
                .path("x-panel-exclusions")
                .properties()
                .forEach(exclusion -> exclusions.put(exclusion.getKey(), strings(exclusion.getValue())));
        JsonNode illustrative = susceptibility.path("x-illustrative-panel");
        return new AntibioticPanels(
                panels,
                exclusions,
                strings(susceptibility.path("x-urine-only")),
                breakpoints.asString(),
                illustrative.isString() && !illustrative.asString().isBlank());
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.values().forEach(value -> values.add(value.asString()));
        return values;
    }
}
