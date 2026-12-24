package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.internal.ConfigFiles.DepartmentFile;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.node.ObjectNode;

/**
 * The department file's optional {@code privacy.minimumCount} (plan M4.8, R1): a department may raise its privacy
 * threshold, from {@code labplatform.privacy.minimum-count} to 50, never lower it; anything else stops startup with a
 * fixed message that never repeats the value. No shipped file sets it.
 */
class DepartmentPrivacyConfigTest {

    private static final String SHAPE =
            "Department file field \"privacy\" must be an object with \"minimumCount\" only: departments/serology.json.";

    private static final String RANGE = "A department's privacy.minimumCount must be a whole number from"
            + " labplatform.privacy.minimum-count to 50: departments/serology.json.";

    @TempDir
    Path temp;

    private static ConfigFiles read(ConfigTree tree, int globalMinimumCount) {
        return new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location(), globalMinimumCount)
                .read();
    }

    private ConfigTree withPrivacy(Consumer<ObjectNode> section) {
        return ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> section.accept(file.putObject("privacy")));
    }

    @Test
    void noShippedDepartmentSetsIt() {
        ConfigFiles shipped =
                new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

        assertThat(shipped.departments())
                .isNotEmpty()
                .allSatisfy(department -> assertThat(department.minimumCount())
                        .as(department.code())
                        .isNull());
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 10, 50})
    void aThresholdFromTheGlobalOneToFiftyIsRead(int value) {
        ConfigTree tree = withPrivacy(privacy -> privacy.put("minimumCount", value));

        DepartmentFile serology = read(tree, 5).department("serology").orElseThrow();

        assertThat(serology.minimumCount()).isEqualTo(value);
        assertThat(read(tree, 5).department("haem-chem").orElseThrow().minimumCount())
                .as("another department keeps the global threshold")
                .isNull();
    }

    /** Round 4, finding 6: the same upper bound as the global setting. */
    @Test
    void fiftyOneIsRefused() {
        ConfigTree tree = withPrivacy(privacy -> privacy.put("minimumCount", 51));

        assertThatThrownBy(() -> read(tree, 5))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(RANGE);
    }

    @Test
    void aThresholdBelowTheGlobalOneIsRefused() {
        ConfigTree tree = withPrivacy(privacy -> privacy.put("minimumCount", 7));

        assertThat(read(tree, 7).department("serology").orElseThrow().minimumCount())
                .isEqualTo(7);
        assertThatThrownBy(() -> read(tree, 8))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(RANGE);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("notWholeNumbersInRange")
    void anyOtherValueIsRefused(String kind, Consumer<ObjectNode> section) {
        ConfigTree tree = withPrivacy(section);

        assertThatThrownBy(() -> read(tree, 5))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(RANGE)
                .message()
                .doesNotContain("4000000000");
    }

    static Stream<Arguments> notWholeNumbersInRange() {
        return Stream.of(
                Arguments.of("4", (Consumer<ObjectNode>) privacy -> privacy.put("minimumCount", 4)),
                Arguments.of("0", (Consumer<ObjectNode>) privacy -> privacy.put("minimumCount", 0)),
                Arguments.of("a decimal", (Consumer<ObjectNode>) privacy -> privacy.put("minimumCount", 7.5)),
                Arguments.of("text", (Consumer<ObjectNode>) privacy -> privacy.put("minimumCount", "7")),
                Arguments.of("null", (Consumer<ObjectNode>) privacy -> privacy.putNull("minimumCount")),
                Arguments.of(
                        "beyond an int", (Consumer<ObjectNode>) privacy -> privacy.put("minimumCount", 4000000000L)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("badShapes")
    void aSectionOfAnotherShapeIsRefused(String kind, Consumer<ObjectNode> file) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file);

        assertThatThrownBy(() -> read(tree, 5))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(SHAPE);
    }

    static Stream<Arguments> badShapes() {
        return Stream.of(
                Arguments.of("null", (Consumer<ObjectNode>) file -> file.putNull("privacy")),
                Arguments.of("a number", (Consumer<ObjectNode>) file -> file.put("privacy", 10)),
                Arguments.of("empty", (Consumer<ObjectNode>) file -> file.putObject("privacy")),
                Arguments.of("another key", (Consumer<ObjectNode>) file ->
                        file.putObject("privacy").put("minimumCount", 10).put("rounding", 5)),
                Arguments.of("a misspelt key", (Consumer<ObjectNode>)
                        file -> file.putObject("privacy").put("minimumcount", 10)));
    }

    /** The two-argument reader (the tests' and the earlier callers') uses the default global threshold of 5. */
    @Test
    void theReaderWithoutAGlobalThresholdUsesFive() {
        ConfigTree five = withPrivacy(privacy -> privacy.put("minimumCount", 5));
        ConfigTree four = ConfigTree.copyOfRealConfig(temp.resolve("four"))
                .edit(
                        "departments/serology.json",
                        file -> file.putObject("privacy").put("minimumCount", 4));

        assertThat(new ConfigFileReader(new PathMatchingResourcePatternResolver(), five.location())
                        .read()
                        .department("serology")
                        .orElseThrow()
                        .minimumCount())
                .isEqualTo(5);
        assertThatThrownBy(
                        () -> new ConfigFileReader(new PathMatchingResourcePatternResolver(), four.location()).read())
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(RANGE);
    }
}
