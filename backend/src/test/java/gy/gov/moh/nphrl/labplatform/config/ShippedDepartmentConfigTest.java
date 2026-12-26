package gy.gov.moh.nphrl.labplatform.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the shipped department files may not switch on before a plan amendment records the decision (main-application
 * plan, stage M3, section 5a (e)): no shipped department is sealed until decision row 15 (the HLA tier) is recorded.
 * Step M3.8 adds the identified view (rows 3 and 4): no shipped department switches it on. Reads the files as
 * shipped, without a Spring context.
 */
class ShippedDepartmentConfigTest {

    private static final Path DEPARTMENTS = Path.of("src/main/resources/config/departments");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void noShippedDepartmentIsSealed() throws IOException {
        List<Path> files = departmentFiles();

        assertThat(files).as("the shipped department files").hasSizeGreaterThanOrEqualTo(3);
        for (Path file : files) {
            JsonNode sealed = JSON.readTree(Files.readString(file)).get("sealed");
            assertThat(sealed).as("%s states \"sealed\"", file.getFileName()).isNotNull();
            assertThat(sealed.isBoolean())
                    .as("%s: a JSON boolean", file.getFileName())
                    .isTrue();
            assertThat(sealed.booleanValue())
                    .as("%s is sealed before decision row 15 is recorded", file.getFileName())
                    .isFalse();
        }
    }

    /**
     * Step M3.8: no shipped department switches the identified view on until a plan amendment records decision rows 3
     * and 4 (the Director's DPIA, the head of TB); each file states the flag as a JSON boolean.
     */
    @Test
    void noShippedDepartmentSwitchesTheIdentifiedViewOn() throws IOException {
        List<Path> files = departmentFiles();

        assertThat(files).as("the shipped department files").hasSizeGreaterThanOrEqualTo(3);
        for (Path file : files) {
            JsonNode identifiedView = JSON.readTree(Files.readString(file)).get("identifiedView");
            assertThat(identifiedView)
                    .as("%s states \"identifiedView\"", file.getFileName())
                    .isNotNull();
            assertThat(identifiedView.isBoolean())
                    .as("%s: a JSON boolean", file.getFileName())
                    .isTrue();
            assertThat(identifiedView.booleanValue())
                    .as("%s switches the identified view on before rows 3 and 4 are recorded", file.getFileName())
                    .isFalse();
        }
    }

    private static List<Path> departmentFiles() throws IOException {
        try (Stream<Path> listed = Files.list(DEPARTMENTS)) {
            return listed.filter(path -> path.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .toList();
        }
    }
}
