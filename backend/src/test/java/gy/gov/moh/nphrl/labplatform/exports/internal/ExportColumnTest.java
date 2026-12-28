package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The help text of the {@code Value} column (S3.6 polish, plan S3.13's note on {@code ExportColumn}): its examples are
 * the qualitative tests the configuration offers with a numeric field, so the <i>Columns</i> sheet never names a test
 * the departments no longer run.
 */
class ExportColumnTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void theValueColumnNamesEveryOfferedQualitativeTestWithANumericFieldAndNoRetiredOne() throws IOException {
        JsonNode serology;
        try (InputStream in = getClass().getResourceAsStream("/config/departments/serology.json")) {
            assertThat(in).as("the Serology configuration").isNotNull();
            serology = JSON.readTree(in);
        }
        List<String> offered = new ArrayList<>();
        List<String> retired = new ArrayList<>();
        for (JsonNode test : serology.get("tests")) {
            if (test.get("valueField").isNull()) {
                continue;
            }
            boolean isRetired = test.has("retired") && test.get("retired").asBoolean();
            (isRetired ? retired : offered).add(test.get("name").asString());
        }

        assertThat(offered).as("offered tests with a numeric field").isNotEmpty();
        assertThat(retired).as("retired tests with a numeric field").isNotEmpty();
        String meaning = ExportColumn.VALUE.meaning();
        for (String name : offered) {
            assertThat(meaning).contains(name);
        }
        for (String name : retired) {
            assertThat(meaning).doesNotContain(name);
        }
    }
}
