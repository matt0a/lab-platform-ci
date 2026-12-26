package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.Organisms;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.ReleaseFile;
import gy.gov.moh.nphrl.labplatform.config.internal.OrganismReleaseFile.Parsed;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The organisms release file's parser, {@link OrganismReleaseFile} (main-application plan, stage 6, 5e (c); step M6.4),
 * reader-level: files only, no database. The shipped file is read whole; each refused case is an
 * edit of a copy of it (in place: no database holds a stored release here, 5e (a), "Editing a current file in place
 * stays allowed in tests that only read files").
 *
 * <p>The organisms are the culture form's; the test-only codes are named as such. Nothing here names an antibiotic.
 */
class OrganismReleaseFileTest {

    private static final String CURRENT = "reference/organisms.json";

    /** The shipped release 1 is read with the culture form's 23 organisms and its six groups, each in file order. */
    @Test
    void theShippedReleaseIsReadWithEveryGroupAndOrganismInFileOrder() {
        List<ReleaseFile> releases = new ReferenceReleaseReader(
                        new PathMatchingResourcePatternResolver(), "classpath:config/")
                .read()
                .get(ReferenceKind.ORGANISMS);

        assertThat(releases).extracting(ReleaseFile::number).containsExactly(1);
        Parsed parsed = OrganismReleaseFile.parse(releases.getFirst().content(), CURRENT);
        assertThat(parsed.groupCodes())
                .containsExactly(
                        "ENTEROBACTERALES", "P_AERUGINOSA", "A_BAUMANNII", "S_AUREUS", "E_FAECALIS_FAECIUM", "OTHER");
        assertThat(parsed.organisms()).hasSize(23);
        assertThat(parsed.organisms())
                .extracting(OrganismReleaseFile.OrganismEntry::order)
                .containsExactlyElementsOf(
                        java.util.stream.IntStream.range(0, 23).boxed().toList());
        assertThat(parsed.organisms())
                .filteredOn(organism -> organism.kind() == Organisms.Kind.CATCH_ALL)
                .extracting(OrganismReleaseFile.OrganismEntry::code)
                .containsExactly("OTHER_ORGANISM");
        // The plan's two fixed values (5e (c)) and the catch-all's pair; the other 21 are the builder's reading of the
        // names, recorded for the review's second reading in M6.4's evidence.
        assertThat(parsed.organisms())
                .filteredOn(organism -> organism.code().equals("OTHER_ORGANISM"))
                .extracting(OrganismReleaseFile.OrganismEntry::gram)
                .containsExactly(Organisms.Gram.OTHER);
        assertThat(parsed.organisms())
                .filteredOn(organism -> organism.code().equals("ENTEROBACTER_CLOACAE"))
                .extracting(OrganismReleaseFile.OrganismEntry::kind)
                .containsExactly(Organisms.Kind.SPECIES_GROUP);
        assertThat(parsed.organisms())
                .allSatisfy(organism -> assertThat(organism.replacedBy()).isNull());
        assertThat(releases.getFirst().codes())
                .as("the leave-out check's codes: the groups', then the organisms'")
                .hasSize(6 + 23)
                .startsWith("ENTEROBACTERALES")
                .endsWith("OTHER_ORGANISM");
    }

    /** Every refused shape: one message, naming the file. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "no groups array",
                "an extra top-level key",
                "a group without its label",
                "a group with an empty label",
                "a label run with an extra key",
                "a label run with empty text",
                "an organism without replacedBy",
                "an organism with an extra key",
                "an unknown kind",
                "an unknown Gram reaction",
                "a lower-case group code",
                "a replacedBy that is not a code",
                "an active flag that is text"
            })
    void aFileOfTheWrongShapeIsRefusedNamingTheFile(String change, @TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(CURRENT, edit(change));

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(OrganismReleaseFile.shape(CURRENT));
    }

    @Test
    void aGroupCodeTwiceIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(CURRENT, file -> ((ObjectNode) groups(file).get(1)).put("code", "ENTEROBACTERALES"));

        assertThatThrownBy(() -> read(tree)).hasMessage(OrganismReleaseFile.groupTwice("ENTEROBACTERALES", CURRENT));
    }

    @Test
    void anOrganismCodeTwiceIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(CURRENT, file -> ((ObjectNode) organisms(file).get(1)).put("code", "ESCHERICHIA_COLI"));

        assertThatThrownBy(() -> read(tree)).hasMessage(OrganismReleaseFile.organismTwice("ESCHERICHIA_COLI", CURRENT));
    }

    /** Two organisms with one name: refused, the message naming the second one's code and not the name. */
    @Test
    void anOrganismNameTwiceIsRefusedNamingTheCodeOnly(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(CURRENT, file -> ((ObjectNode) organisms(file).get(1)).put("name", "Escherichia coli"));

        assertThatThrownBy(() -> read(tree))
                .hasMessage(OrganismReleaseFile.nameTwice("KLEBSIELLA_PNEUMONIAE", CURRENT))
                .hasMessageNotContaining("Escherichia coli");
    }

    @Test
    void aCodeThatIsBothAGroupsAndAnOrganismsIsRefused(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(CURRENT, file -> ((ObjectNode) groups(file).get(5)).put("code", "OTHER_ORGANISM"));

        assertThatThrownBy(() -> read(tree)).hasMessage(OrganismReleaseFile.codeInBothLists("OTHER_ORGANISM", CURRENT));
    }

    /**
     * M6.4 checks references for format only; whether a group or a successor exists is M6.4b's shared check. So an
     * unknown, well-formed {@code groupCode} and {@code replacedBy} are read here (the loader refuses them, from M6.4b).
     */
    @Test
    void anUnknownButWellFormedGroupOrSuccessorIsReadByTheParser(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(CURRENT, file -> {
            ((ObjectNode) organisms(file).get(0)).put("groupCode", "NO_SUCH_GROUP");
            ((ObjectNode) organisms(file).get(1)).put("replacedBy", "NO_SUCH_ORGANISM");
        });

        assertThat(read(tree)).isNotEmpty();
    }

    /**
     * A name or label of the new kinds (an organism group's label, an organism's name, a marker's label and standard
     * name) that is only spaces, only no-break spaces (alone or among spaces) or only a zero-width space is refused with
     * the fixed blank message naming the field's pointer and no text (Erratum 2 to 5e, open point O3 and E42's reader
     * cases): the check reads the scan's normalised copy, so the last three, which {@code String.isBlank()} passes, are
     * refused too. An empty one is refused by the entry's shape check, whose message names the file only.
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("blankFields")
    void aBlankNameOrLabelIsRefusedNamingThePointerOnly(String file, String pointer, String value, @TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(file, root -> setText(root, pointer, value));
        String expected = value.isEmpty()
                ? (file.equals(CURRENT) ? OrganismReleaseFile.shape(file) : ReferenceReleaseReader.markersShape(file))
                : ReferenceReleaseReader.blankText(file, pointer);

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(expected);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> blankFields() {
        List<org.junit.jupiter.params.provider.Arguments> cases = new java.util.ArrayList<>();
        for (String[] field : List.of(
                new String[] {CURRENT, "/groups/2/label"},
                new String[] {CURRENT, "/organisms/3/name"},
                new String[] {MARKERS, "/markers/1/label"},
                new String[] {MARKERS, "/markers/4/standardName"})) {
            for (String value : List.of("", "   ", "\u00A0", " \u00A0 ", "\u200B")) {
                cases.add(org.junit.jupiter.params.provider.Arguments.of(field[0], field[1], value));
            }
        }
        return cases.stream();
    }

    private static final String MARKERS = "reference/markers.json";

    /**
     * A name or label of a stable row over {@link ReferenceReleaseReader#TEXT_LIMIT} characters (R4's CHECKs) is refused
     * by the file's parser with the fixed message naming the field's pointer and no text, not later by the database
     * (unit M6-U2a's code review, round 1, suggestion 6): an organism's name (the organisms parser), a marker's label
     * and its standard name (the markers parser).
     */
    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("limitedFields")
    void aNameOrLabelOverTheLimitIsRefusedNamingThePointerOnly(String file, String pointer, @TempDir Path temp) {
        String tooLong = "q".repeat(ReferenceReleaseReader.TEXT_LIMIT + 1);
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(file, root -> setText(root, pointer, tooLong));

        assertThatThrownBy(() ->
                        new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.textTooLong(file, pointer))
                .hasMessageNotContaining("qqqq");
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> limitedFields() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(CURRENT, "/organisms/3/name"),
                org.junit.jupiter.params.provider.Arguments.of(MARKERS, "/markers/1/label"),
                org.junit.jupiter.params.provider.Arguments.of(MARKERS, "/markers/4/standardName"));
    }

    /**
     * The limit itself is allowed, and characters are counted as PostgreSQL counts them (code points): an organism name
     * of exactly {@link ReferenceReleaseReader#TEXT_LIMIT} characters, another of 150 characters outside the Basic
     * Multilingual Plane (300 Java {@code char}s, which a count of {@code String.length()} would refuse), and a marker
     * label and standard name of exactly the limit are all read.
     */
    @Test
    void aNameOrLabelOfExactlyTheLimitIsReadCountingCodePoints(@TempDir Path temp) {
        String atTheLimit = "q".repeat(ReferenceReleaseReader.TEXT_LIMIT);
        String wide = "\uD835\uDC1A".repeat(150);
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit(CURRENT, root -> {
                    setText(root, "/organisms/3/name", atTheLimit);
                    setText(root, "/organisms/4/name", wide);
                })
                .edit(MARKERS, root -> {
                    setText(root, "/markers/1/label", atTheLimit);
                    setText(root, "/markers/4/standardName", atTheLimit);
                });
        assertThat(wide).hasSize(300);

        assertThat(read(tree)).isNotEmpty();
    }

    /** An organism naming itself in {@code replacedBy} is refused, the message naming its code (suggestion 7). */
    @Test
    void anOrganismThatNamesItselfInReplacedByIsRefused(@TempDir Path temp) {
        String[] code = new String[1];
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(CURRENT, file -> {
            ObjectNode organism = (ObjectNode) organisms(file).get(2);
            code[0] = organism.get("code").asString();
            organism.put("replacedBy", code[0]);
        });

        assertThatThrownBy(() -> read(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(OrganismReleaseFile.replacedBySelf(code[0], CURRENT));
    }

    /** Sets the text at {@code pointer}; a group's label (runs of text) becomes one run holding {@code value}. */
    private static void setText(ObjectNode root, String pointer, String value) {
        String[] parts = pointer.substring(1).split("/");
        ObjectNode entry = (ObjectNode) root.get(parts[0]).get(Integer.parseInt(parts[1]));
        if (parts[2].equals("label") && entry.get("label").isArray()) {
            ArrayNode label = entry.putArray("label");
            label.addObject().put("text", value).put("italic", false);
        } else {
            entry.put(parts[2], value);
        }
    }

    // ---- helpers ----

    private static List<ReleaseFile> read(ConfigTree tree) {
        return new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), tree.location())
                .read()
                .get(ReferenceKind.ORGANISMS);
    }

    private static ArrayNode groups(ObjectNode file) {
        return (ArrayNode) file.get("groups");
    }

    private static ArrayNode organisms(ObjectNode file) {
        return (ArrayNode) file.get("organisms");
    }

    private static Consumer<ObjectNode> edit(String change) {
        return file -> {
            ObjectNode group = (ObjectNode) groups(file).get(0);
            ObjectNode organism = (ObjectNode) organisms(file).get(0);
            switch (change) {
                case "no groups array" -> file.remove("groups");
                case "an extra top-level key" -> file.put("note", "An extra key.");
                case "a group without its label" -> group.remove("label");
                case "a group with an empty label" -> group.putArray("label");
                case "a label run with an extra key" ->
                    ((ObjectNode) group.get("label").get(0)).put("bold", false);
                case "a label run with empty text" ->
                    ((ObjectNode) group.get("label").get(0)).put("text", "");
                case "an organism without replacedBy" -> organism.remove("replacedBy");
                case "an organism with an extra key" -> organism.put("whonet", "ECO");
                case "an unknown kind" -> organism.put("kind", "GENUS");
                case "an unknown Gram reaction" -> organism.put("gram", "VARIABLE");
                case "a lower-case group code" -> organism.put("groupCode", "enterobacterales");
                case "a replacedBy that is not a code" -> organism.put("replacedBy", "e coli");
                case "an active flag that is text" -> organism.put("active", "true");
                default -> throw new IllegalArgumentException(change);
            }
        };
    }
}
