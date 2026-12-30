package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;

/**
 * The expert-vocabulary release file (main-application plan, stage 6, step M6.6):
 * {@code config/reference/expert-vocabulary.json} and its history copies, which hold the kind's two code lists, the
 * phenotype wordings and the confidence levels. Its entry parser (called by {@link ReferenceReleaseReader} on every
 * release file of the kind), the parse the projection ({@link ExpertVocabularyProjection}) reads a release with, and
 * the values of its one declared reference field ({@link ReferenceFields}, row 5).
 *
 * <p><b>The file</b> (the builder's definition, for the next erratum; the plan names the columns and "its two arrays",
 * not the keys): an object with exactly {@code x-illustrative}, {@code x-release}, {@code phenotypes} and
 * {@code confidenceLevels}. Release 1 ships with both arrays empty (M7-Q5).
 *
 * <ul>
 *   <li>A phenotype has exactly {@code code}, {@code label} and {@code antibioticClassLabel} (each text that is not
 *       blank, at most {@link ReferenceReleaseReader#TEXT_LIMIT} characters), {@code relatesToMarker} (a code, or null)
 *       and {@code active}.
 *   <li>A confidence level has exactly {@code code}, {@code label} (text that is not blank, at most
 *       {@link ReferenceReleaseReader#TEXT_LIMIT} characters) and {@code active}; its order is its place in the array,
 *       0 first.
 *   <li>Each code once in its list, and no code in both lists, so the kind's "leaves out" check, over both lists' codes,
 *       cannot take a dropped level for a kept phenotype (as {@link OrganismReleaseFile} does for its two lists). That
 *       holds within one file; across releases the loader also compares list by list, so a code moved from one list to
 *       the other in a later release is refused (unit M6-U2b's review round 1, finding 1).
 * </ul>
 *
 * Key sets are closed (Erratum 2 to 5e, E29). Wordings are read for reporting only: what the instrument flags,
 * never a choice of antibiotic (D51, D71, D73, D75); the reference text scan has read every one before this parser.
 */
final class ExpertVocabularyReleaseFile {

    static final Set<String> FILE_KEYS =
            Set.of("x-illustrative", ReferenceReleaseReader.RELEASE_HEADER, "phenotypes", "confidenceLevels");

    static final Set<String> PHENOTYPE_KEYS =
            Set.of("code", "label", "antibioticClassLabel", "relatesToMarker", "active");

    static final Set<String> CONFIDENCE_KEYS = Set.of("code", "label", "active");

    private ExpertVocabularyReleaseFile() {}

    /** One phenotype wording of a release. */
    record PhenotypeEntry(
            String code, String label, String antibioticClassLabel, String relatesToMarker, boolean active) {

        PhenotypeEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(antibioticClassLabel, "antibioticClassLabel");
        }
    }

    /**
     * One confidence level of a release.
     *
     * @param order its place in the file's {@code confidenceLevels} array, 0 first
     */
    record ConfidenceEntry(String code, String label, boolean active, int order) {

        ConfidenceEntry {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(label, "label");
        }
    }

    /** A parsed release: its phenotypes and confidence levels, each in file order. */
    record Parsed(List<PhenotypeEntry> phenotypes, List<ConfidenceEntry> confidenceLevels) {

        Parsed {
            phenotypes = List.copyOf(phenotypes);
            confidenceLevels = List.copyOf(confidenceLevels);
        }

        /** Every code, the phenotypes' then the levels', in file order (the "leaves out" check). */
        List<String> codes() {
            List<String> codes = new ArrayList<>();
            phenotypes.forEach(phenotype -> codes.add(phenotype.code()));
            confidenceLevels.forEach(level -> codes.add(level.code()));
            return List.copyOf(codes);
        }

        /**
         * What the reader hands the loader: the codes, the file's two code lists (phenotypes and confidence levels,
         * each whole, active and retired) and the values of the kind's one declared reference field, every phenotype's
         * {@code relatesToMarker} that is not null, in file order (row 5 of E22's "The references").
         */
        ReferenceReleaseReader.Parsed forReader() {
            return new ReferenceReleaseReader.Parsed(
                    codes(),
                    Map.of(
                            ReferenceFields.TargetList.EXPERT_PHENOTYPE,
                            phenotypes.stream()
                                    .map(PhenotypeEntry::code)
                                    .collect(Collectors.toCollection(LinkedHashSet::new)),
                            ReferenceFields.TargetList.EXPERT_CONFIDENCE,
                            confidenceLevels.stream()
                                    .map(ConfidenceEntry::code)
                                    .collect(Collectors.toCollection(LinkedHashSet::new))),
                    Map.of(
                            ReferenceFields.EXPERT_PHENOTYPE_RELATES_TO_MARKER,
                            phenotypes.stream()
                                    .map(PhenotypeEntry::relatesToMarker)
                                    .filter(Objects::nonNull)
                                    .toList()));
        }
    }

    /** An expert-vocabulary file of the wrong shape. */
    static String shape(String path) {
        return "An expert-vocabulary release needs a \"phenotypes\" array of entries, each with exactly code, label,"
                + " antibioticClassLabel, relatesToMarker (a code or null) and active, and a \"confidenceLevels\" array"
                + " of entries, each with exactly code, label and active (and only x-illustrative and x-release beside"
                + " the arrays): " + path + ".";
    }

    /** A code twice in one list, or in both lists. */
    static String codeTwice(String code, String path) {
        return "Expert vocabulary code listed twice: " + code + " in " + path + ".";
    }

    /**
     * Parses and checks one expert-vocabulary release file.
     *
     * @throws ConfigLoadException with one of the messages above
     */
    static Parsed parse(JsonNode root, String path) {
        if (!FILE_KEYS.equals(Set.copyOf(root.propertyNames()))
                || !root.path("phenotypes").isArray()
                || !root.path("confidenceLevels").isArray()) {
            throw new ConfigLoadException(shape(path));
        }
        Set<String> codes = new HashSet<>();
        List<PhenotypeEntry> phenotypes = new ArrayList<>();
        for (JsonNode node : root.path("phenotypes")) {
            if (!node.isObject() || !PHENOTYPE_KEYS.equals(Set.copyOf(node.propertyNames()))) {
                throw new ConfigLoadException(shape(path));
            }
            JsonNode marker = node.get("relatesToMarker");
            if (!isCode(node.get("code"))
                    || !isNonEmptyText(node.get("label"))
                    || !isNonEmptyText(node.get("antibioticClassLabel"))
                    || !(marker.isNull() || isCode(marker))
                    || !node.get("active").isBoolean()) {
                throw new ConfigLoadException(shape(path));
            }
            String pointer = "/phenotypes/" + phenotypes.size();
            ReferenceReleaseReader.refuseBlank(node.get("label").asString(), path, pointer + "/label");
            ReferenceReleaseReader.refuseBlank(
                    node.get("antibioticClassLabel").asString(), path, pointer + "/antibioticClassLabel");
            ReferenceReleaseReader.refuseTooLong(node.get("label").asString(), path, pointer + "/label");
            ReferenceReleaseReader.refuseTooLong(
                    node.get("antibioticClassLabel").asString(), path, pointer + "/antibioticClassLabel");
            String code = node.get("code").asString();
            if (!codes.add(code)) {
                throw new ConfigLoadException(codeTwice(code, path));
            }
            phenotypes.add(new PhenotypeEntry(
                    code,
                    node.get("label").asString(),
                    node.get("antibioticClassLabel").asString(),
                    marker.isNull() ? null : marker.asString(),
                    node.get("active").booleanValue()));
        }
        List<ConfidenceEntry> levels = new ArrayList<>();
        int order = 0;
        for (JsonNode node : root.path("confidenceLevels")) {
            if (!node.isObject()
                    || !CONFIDENCE_KEYS.equals(Set.copyOf(node.propertyNames()))
                    || !isCode(node.get("code"))
                    || !isNonEmptyText(node.get("label"))
                    || !node.get("active").isBoolean()) {
                throw new ConfigLoadException(shape(path));
            }
            ReferenceReleaseReader.refuseBlank(
                    node.get("label").asString(), path, "/confidenceLevels/" + order + "/label");
            ReferenceReleaseReader.refuseTooLong(
                    node.get("label").asString(), path, "/confidenceLevels/" + order + "/label");
            String code = node.get("code").asString();
            if (!codes.add(code)) {
                throw new ConfigLoadException(codeTwice(code, path));
            }
            levels.add(new ConfidenceEntry(
                    code, node.get("label").asString(), node.get("active").booleanValue(), order++));
        }
        return new Parsed(phenotypes, levels);
    }

    private static boolean isCode(JsonNode node) {
        return node.isString()
                && ReferenceReleaseReader.CODE.matcher(node.asString()).matches();
    }

    private static boolean isNonEmptyText(JsonNode node) {
        return node.isString() && !node.asString().isEmpty();
    }
}
