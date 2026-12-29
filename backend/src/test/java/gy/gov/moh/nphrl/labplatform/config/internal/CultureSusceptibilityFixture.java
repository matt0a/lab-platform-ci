package gy.gov.moh.nphrl.labplatform.config.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Test-only culture form versions with per-antibiotic susceptibility results (plan S3b.13 U1b): a copy of the published
 * {@code culture.v2} whose isolate entry gains the optional {@code susceptibility} object with the invented,
 * illustrative panel of the plan ("The panel", D106), its hints and the matching if/then rules, built from a
 * {@link Spec} so a test can change one thing. The published {@code culture.v3} (U1c) equals this fixture's v3 apart
 * from its help text and note ({@code ConfigFileReaderTest.thePublishedCultureVersion3IsTheFixturesPanel}).
 * The antibiotic names come from the tree's own {@code antibiotics.json}.
 */
final class CultureSusceptibilityFixture {

    /** The pinned illustrative-panel line (plan S3b.13, "Labelling"). */
    static final String ILLUSTRATIVE_PANEL = "Illustrative antibiotic panel: made up from the antibiotics NPHRL"
            + " Microbiology was seen to test, until Microbiology supplies its panels.";

    static final String BREAKPOINTS = "CLSI M100, 36th edition";

    private static final String CULTURE = "forms/micro/culture";

    private CultureSusceptibilityFixture() {}

    /** One caption run of a panel label. */
    record Run(String text, boolean italic) {}

    /**
     * What the fixture's panel says.
     *
     * @param panels group to its antibiotic codes, in panel order
     * @param labels group to its caption runs
     * @param exclusions organism to the codes not reported for it
     * @param urineOnly codes recorded for urine isolates only
     */
    record Spec(
            Map<String, List<String>> panels,
            Map<String, List<Run>> labels,
            Map<String, List<String>> exclusions,
            List<String> urineOnly) {

        /** The invented panel of the plan (approved preview, 25 Nov 2026). */
        static Spec invented() {
            Map<String, List<String>> panels = new LinkedHashMap<>();
            panels.put(
                    "ENTEROBACTERALES",
                    List.of("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS"));
            panels.put("P_AERUGINOSA", List.of("TZP", "CAZ", "IPM", "CIP"));
            panels.put("A_BAUMANNII", List.of("CAZ", "IPM", "GEN", "AMK", "CIP", "SXT"));
            panels.put("S_AUREUS", List.of("OXA", "CIP", "SXT", "ERY", "CLI", "VAN", "LNZ"));
            panels.put("E_FAECALIS_FAECIUM", List.of("AMP", "NIT", "VAN", "LNZ"));
            Map<String, List<Run>> labels = new LinkedHashMap<>();
            labels.put("ENTEROBACTERALES", List.of(new Run("Enterobacterales", false)));
            labels.put("P_AERUGINOSA", List.of(new Run("Pseudomonas aeruginosa", true)));
            labels.put("A_BAUMANNII", List.of(new Run("Acinetobacter baumannii", true), new Run(" complex", false)));
            labels.put("S_AUREUS", List.of(new Run("Staphylococcus aureus", true)));
            labels.put(
                    "E_FAECALIS_FAECIUM",
                    List.of(
                            new Run("Enterococcus faecalis", true),
                            new Run(" and ", false),
                            new Run("E. faecium", true)));
            Map<String, List<String>> exclusions = new LinkedHashMap<>();
            exclusions.put("KLEBSIELLA_PNEUMONIAE", List.of("AMP", "FOS"));
            exclusions.put("KLEBSIELLA_OXYTOCA", List.of("AMP", "FOS"));
            exclusions.put("ENTEROBACTER_CLOACAE", List.of("AMP", "CXM", "FOS"));
            exclusions.put("CITROBACTER_FREUNDII", List.of("AMP", "CXM", "FOS"));
            exclusions.put("SERRATIA_MARCESCENS", List.of("AMP", "CXM", "NIT", "FOS"));
            exclusions.put("MORGANELLA_MORGANII", List.of("AMP", "CXM", "NIT", "FOS"));
            exclusions.put("PROTEUS_MIRABILIS", List.of("NIT", "FOS"));
            exclusions.put("SALMONELLA_SPP", List.of("CXM", "IPM", "GEN", "AMK", "NOR", "NIT", "FOS"));
            exclusions.put("SHIGELLA_SPP", List.of("CXM", "IPM", "GEN", "AMK", "NOR", "NIT", "FOS"));
            return new Spec(panels, labels, exclusions, List.of("NIT", "NOR", "FOS"));
        }

        /** This spec with {@code code} taken off every panel, exclusion and the urine-only list. */
        Spec without(String code) {
            Map<String, List<String>> panelsWithout = new LinkedHashMap<>();
            panels.forEach((group, codes) -> panelsWithout.put(group, remove(codes, code)));
            Map<String, List<String>> exclusionsWithout = new LinkedHashMap<>();
            exclusions.forEach((organism, codes) -> {
                List<String> left = remove(codes, code);
                if (!left.isEmpty()) {
                    exclusionsWithout.put(organism, left);
                }
            });
            return new Spec(panelsWithout, labels, exclusionsWithout, remove(urineOnly, code));
        }

        private static List<String> remove(List<String> codes, String code) {
            return codes.stream().filter(c -> !c.equals(code)).toList();
        }

        /** Every code on some panel, in the order of {@code reference} (the antibiotic list's order). */
        List<String> codes(List<String> reference) {
            Set<String> used = new LinkedHashSet<>();
            panels.values().forEach(used::addAll);
            return reference.stream().filter(used::contains).toList();
        }
    }

    /**
     * Writes version {@code version} of the culture form, a copy of {@code culture.v2} with susceptibility results per
     * {@code spec}, changed by {@code change}, and points {@code micro.json} at it when {@code reference} is true.
     */
    static ConfigTree publish(ConfigTree tree, int version, Spec spec, Consumer<ObjectNode> change, boolean reference) {
        ObjectNode schema =
                schema(tree.read(CULTURE + ".v2.schema.json"), tree.read("antibiotics.json"), spec, version);
        change.accept(schema);
        tree.write(CULTURE + ".v" + version + ".schema.json", schema);
        ObjectNode ui = tree.read(CULTURE + ".v2.ui.json");
        ui.put("version", version);
        tree.write(CULTURE + ".v" + version + ".ui.json", ui);
        return reference ? tree.reference("micro", "culture", version) : tree;
    }

    /** {@link #publish} with the invented panel, unchanged, referenced. */
    static ConfigTree publish(ConfigTree tree, int version) {
        return publish(tree, version, Spec.invented(), schema -> {}, true);
    }

    /** The culture v2 schema {@code v2} with susceptibility results per {@code spec}, as version {@code version}. */
    static ObjectNode schema(ObjectNode v2, ObjectNode antibioticsFile, Spec spec, int version) {
        ObjectNode schema = v2.deepCopy();
        schema.put("$id", "nphrl:micro/culture/v" + version);
        schema.put(
                "x-illustrative",
                schema.path("x-illustrative").asString() + " The antibiotic panel is invented (D106), test only.");
        ObjectNode item = isolate(schema);
        ObjectNode organism = (ObjectNode) item.get("properties").get("organism");

        Map<String, String> names = new LinkedHashMap<>();
        antibioticsFile
                .get("antibiotics")
                .forEach(a -> names.put(a.get("code").asString(), a.get("name").asString()));
        List<String> codes = spec.codes(new ArrayList<>(names.keySet()));

        ObjectNode susceptibility = ((ObjectNode) item.get("properties")).putObject("susceptibility");
        susceptibility.put("type", "object");
        susceptibility.put("title", "Susceptibility results");
        susceptibility.put(
                "description",
                "Record S, I or R as reported (VITEK 2 or disk diffusion). Leave an antibiotic on Not tested if it was"
                        + " not tested or not reported.");
        susceptibility.put("additionalProperties", false);
        ObjectNode properties = susceptibility.putObject("properties");
        for (String code : codes) {
            ObjectNode property = properties.putObject(code);
            property.put("type", "string");
            property.putArray("enum").add("S").add("I").add("R");
            property.put("title", names.getOrDefault(code, code));
            property.putObject("x-enum-labels")
                    .put("S", "Susceptible")
                    .put("I", "Intermediate")
                    .put("R", "Resistant");
        }
        ArrayNode panels = susceptibility.putArray("x-panels");
        spec.panels().forEach((group, groupCodes) -> {
            ObjectNode panel = panels.addObject();
            panel.put("group", group);
            ArrayNode label = panel.putArray("label");
            spec.labels()
                    .getOrDefault(group, List.of(new Run(group, false)))
                    .forEach(run -> label.addObject().put("text", run.text()).put("italic", run.italic()));
            ArrayNode list = panel.putArray("antibiotics");
            groupCodes.forEach(list::add);
        });
        if (!spec.exclusions().isEmpty()) {
            ObjectNode exclusions = susceptibility.putObject("x-panel-exclusions");
            spec.exclusions().forEach((code, excluded) -> {
                ArrayNode list = exclusions.putArray(code);
                excluded.forEach(list::add);
            });
        }
        if (!spec.urineOnly().isEmpty()) {
            ArrayNode urineOnly = susceptibility.putArray("x-urine-only");
            spec.urineOnly().forEach(urineOnly::add);
        }
        susceptibility.put("x-breakpoints", BREAKPOINTS);
        susceptibility.put("x-illustrative-panel", ILLUSTRATIVE_PANEL);

        // The rules: one block per group with a panel (the codes not on it set to false), one per excluded organism,
        // and susceptibility: false for the organisms of a group without a panel.
        Map<String, List<String>> organismsByGroup = new LinkedHashMap<>();
        organism.get("x-enum-groups")
                .properties()
                .forEach(entry -> organismsByGroup
                        .computeIfAbsent(entry.getValue().asString(), group -> new ArrayList<>())
                        .add(entry.getKey()));
        ArrayNode rules = (ArrayNode) item.get("allOf");
        organismsByGroup.forEach((group, organisms) -> {
            List<String> panel = spec.panels().get(group);
            if (panel == null) {
                rule(rules, organisms).putObject("then").putObject("properties").put("susceptibility", false);
                return;
            }
            List<String> off =
                    codes.stream().filter(code -> !panel.contains(code)).toList();
            if (!off.isEmpty()) {
                narrow(rule(rules, organisms), off);
            }
        });
        spec.exclusions().forEach((code, excluded) -> narrow(rule(rules, List.of(code)), excluded));
        return schema;
    }

    static ObjectNode isolate(ObjectNode schema) {
        return (ObjectNode) schema.get("properties").get("isolates").get("items");
    }

    static ObjectNode susceptibility(ObjectNode schema) {
        return (ObjectNode) isolate(schema).get("properties").get("susceptibility");
    }

    /** A new if/then block whose {@code if} matches {@code organisms}; returns the block. */
    private static ObjectNode rule(ArrayNode rules, List<String> organisms) {
        ObjectNode block = rules.addObject();
        ObjectNode condition = block.putObject("if");
        ObjectNode organism = condition.putObject("properties").putObject("organism");
        if (organisms.size() == 1) {
            organism.put("const", organisms.getFirst());
        } else {
            ArrayNode values = organism.putArray("enum");
            organisms.forEach(values::add);
        }
        condition.putArray("required").add("organism");
        return block;
    }

    private static void narrow(ObjectNode block, List<String> off) {
        ObjectNode target = block.putObject("then").putObject("properties").putObject("susceptibility");
        target.put("type", "object");
        ObjectNode properties = target.putObject("properties");
        off.forEach(code -> properties.put(code, false));
    }

    /** The organism codes of the v2 form, in order (test convenience). */
    static List<String> organisms(JsonNode schema) {
        List<String> codes = new ArrayList<>();
        isolate((ObjectNode) schema).at("/properties/organism/enum").forEach(code -> codes.add(code.asString()));
        return codes;
    }
}
