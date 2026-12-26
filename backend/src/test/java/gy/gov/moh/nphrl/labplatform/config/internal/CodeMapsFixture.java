package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Files;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Edits of a code-maps release for M6.8's tests (main-application plan, stage 6, 5e (g); 5e (i): invented fixture
 * releases), applied by {@link ConfigTree#addRelease} to the tree's current {@code reference/code-maps.json}, or to a
 * first release when the tree has none, whose {@code maps} array the edit creates. Every outside value here is an
 * invented test spelling, never a value of a real outside system (the laboratory's Vitek, DisaLab and WHONET lists are
 * not available): the {@code TST-} codes and the "(test only)" names.
 *
 * <p><b>Release 1 ships</b> (decision D347): it maps each of the 17 antibiotic codes to itself as its WHONET code, both
 * ways. A platform code has at most one outside code outward per code system, so on a tree {@link #base()} writes its
 * antibiotic spellings in the {@value #TREE_SYSTEM} system, beside the shipped WHONET rows, never over them; the
 * stand-alone file of the parser's tests ({@link #standalone}), which has no shipped release under it, keeps them in
 * WHONET.
 */
final class CodeMapsFixture {

    /** The code system of the base release's antibiotic spellings on a tree (the shipped release maps WHONET). */
    static final String TREE_SYSTEM = "DISALAB";

    /** A test-only spelling of AMP, mapped both ways in the base release. */
    static final String AMP_VALUE = "TST-AMP";

    /** A test-only spelling of CIP, both ways in the base release. */
    static final String CIP_VALUE = "TST-CIP";

    /** A test-only spelling of GEN, both ways in the base release. */
    static final String GEN_VALUE = "TST-GEN";

    /** A test-only Vitek-style name of ESCHERICHIA_COLI, inward only in the base release. */
    static final String ECOLI_NAME = "Test organism name A (test only)";

    private CodeMapsFixture() {}

    /**
     * The base release's entries on a tree: three antibiotics in {@value #TREE_SYSTEM} both ways and one organism name
     * inward, appended to the shipped release's rows. Adds them unless {@value #AMP_VALUE} is already listed, so it may
     * be applied to every release of a tree.
     */
    static Consumer<ObjectNode> base() {
        return baseIn(TREE_SYSTEM);
    }

    /** The base entries with the antibiotic spellings in {@code system}. */
    private static Consumer<ObjectNode> baseIn(String system) {
        return file -> {
            for (JsonNode entry : maps(file)) {
                if (entry.get("externalValue").asString().equals(AMP_VALUE)) {
                    return;
                }
            }
            add(file, "ANTIBIOTIC", system, AMP_VALUE, "AMP", "BOTH");
            add(file, "ANTIBIOTIC", system, CIP_VALUE, "CIP", "BOTH");
            add(file, "ANTIBIOTIC", system, GEN_VALUE, "GEN", "BOTH");
            add(file, "ORGANISM", "VITEK_NAME", ECOLI_NAME, "ESCHERICHIA_COLI", "INBOUND");
        };
    }

    /** The edit that appends one entry. */
    static Consumer<ObjectNode> adding(
            String codeKind, String codeSystem, String externalValue, String platformCode, String direction) {
        return file -> add(file, codeKind, codeSystem, externalValue, platformCode, direction);
    }

    /**
     * The edit that makes sure one entry of {@code codeKind} and {@code codeSystem} maps {@code externalValue} inward to
     * {@code platformCode}: it sets the platform code of the entry with that outside value, or appends one, so it may be
     * applied to two releases in a row.
     */
    static Consumer<ObjectNode> setting(String codeKind, String codeSystem, String externalValue, String platformCode) {
        return file -> {
            for (JsonNode entry : maps(file)) {
                if (entry.get("codeKind").asString().equals(codeKind)
                        && entry.get("codeSystem").asString().equals(codeSystem)
                        && entry.get("externalValue").asString().equals(externalValue)) {
                    ((ObjectNode) entry).put("platformCode", platformCode);
                    return;
                }
            }
            add(file, codeKind, codeSystem, externalValue, platformCode, "INBOUND");
        };
    }

    /** The edit that sets the platform code and direction of the one entry whose outside value is given. */
    static Consumer<ObjectNode> repointing(String externalValue, String platformCode, String direction) {
        return file -> {
            ObjectNode found = null;
            for (JsonNode entry : maps(file)) {
                if (entry.get("externalValue").asString().equals(externalValue)) {
                    if (found != null) {
                        throw new IllegalStateException("more than one entry with that outside value");
                    }
                    found = (ObjectNode) entry;
                }
            }
            if (found == null) {
                throw new IllegalStateException("no entry with that outside value");
            }
            found.put("platformCode", platformCode).put("direction", direction);
        };
    }

    /** The edit that writes a new outside value in the one entry whose outside value is {@code externalValue}. */
    static Consumer<ObjectNode> revaluing(String externalValue, String newValue) {
        return file -> {
            ObjectNode found = null;
            for (JsonNode entry : maps(file)) {
                if (entry.get("externalValue").asString().equals(externalValue)) {
                    if (found != null) {
                        throw new IllegalStateException("more than one entry with that outside value");
                    }
                    found = (ObjectNode) entry;
                }
            }
            if (found == null) {
                throw new IllegalStateException("no entry with that outside value");
            }
            found.put("externalValue", newValue);
        };
    }

    /** The edit that removes the one entry whose outside value is given. */
    static Consumer<ObjectNode> removing(String externalValue) {
        return file -> {
            ArrayNode maps = maps(file);
            int removed = 0;
            for (int i = maps.size() - 1; i >= 0; i--) {
                if (maps.get(i).get("externalValue").asString().equals(externalValue)) {
                    maps.remove(i);
                    removed++;
                }
            }
            if (removed != 1) {
                throw new IllegalStateException("expected exactly one entry to remove");
            }
        };
    }

    /** The code-map release number of the tree's current file; 0 when the tree has none. */
    static int currentNumber(ConfigTree tree) {
        String current = ReferenceReleaseReader.currentFile(ReferenceKind.CODE_MAPS);
        return Files.exists(tree.path(current))
                ? tree.read(current).at("/x-release/number").intValue()
                : 0;
    }

    /**
     * A whole code-maps release 1 with the base entries, built in memory for the parser's tests (no files, no shipped
     * release under it), its antibiotic spellings in WHONET.
     */
    static ObjectNode standalone(tools.jackson.databind.json.JsonMapper json) {
        ObjectNode file = json.createObjectNode();
        file.put("x-illustrative", "Illustrative values (Decision D12): a test-only code-maps release.");
        file.putObject(ConfigTree.RELEASE_HEADER)
                .put("number", 1)
                .put("approvedByRole", "BIOINFORMATICS_OFFICER")
                .put("approvedOn", "2026-12-25")
                .put("confirmed", false)
                .put("note", "A test-only fixture release.");
        file.putArray("maps");
        baseIn("WHONET").accept(file);
        return file;
    }

    private static void add(
            ObjectNode file,
            String codeKind,
            String codeSystem,
            String externalValue,
            String platformCode,
            String direction) {
        maps(file)
                .addObject()
                .put("codeKind", codeKind)
                .put("codeSystem", codeSystem)
                .put("externalValue", externalValue)
                .put("platformCode", platformCode)
                .put("direction", direction);
    }

    private static ArrayNode maps(ObjectNode file) {
        return file.has("maps") ? (ArrayNode) file.get("maps") : file.putArray("maps");
    }
}
