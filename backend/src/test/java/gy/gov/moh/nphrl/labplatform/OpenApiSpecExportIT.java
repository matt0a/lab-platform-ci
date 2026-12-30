package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Writes the current OpenAPI description to {@code backend/target/openapi/openapi.json} on every
 * {@code ./mvnw verify} (plan step S1.11), so the frontend can generate its client without starting the backend.
 *
 * <p>The frontend's {@code npm run gen:api} can read either source; both describe the same API:
 *
 * <ul>
 *   <li>the live dev server, {@code http://localhost:8080/v3/api-docs} (public in the dev profile only, started
 *       with {@code cd backend && ./mvnw spring-boot:run});
 *   <li>this file, {@code ../backend/target/openapi/openapi.json} relative to {@code frontend/}, after
 *       {@code cd backend && ./mvnw verify} (or {@code ./mvnw verify -Dit.test=OpenApiSpecExportIT}).
 * </ul>
 *
 * <p>The file is deterministic: object keys sorted recursively (array order kept, it is meaningful), two-space
 * indentation, {@code \n} line endings on every OS and a final newline. The same build always writes the same
 * bytes, so a regenerated client only changes when the API changed. The file is a build output: not committed.
 */
class OpenApiSpecExportIT extends OpenApiSpecTestSupport {

    static final Path EXPORT_FILE = Path.of("target", "openapi", "openapi.json");

    @Test
    void writesTheDescriptionDeterministically() throws Exception {
        String first = canonical(apiDocs());
        String second = canonical(apiDocs());
        assertThat(second).as("same description on every request").isEqualTo(first);

        Files.createDirectories(EXPORT_FILE.getParent());
        Files.writeString(EXPORT_FILE, first, StandardCharsets.UTF_8);

        String written = Files.readString(EXPORT_FILE, StandardCharsets.UTF_8);
        assertThat(written).isEqualTo(first).endsWith("}\n").doesNotContain("\r");
        JsonNode reread = jsonMapper.readTree(written);
        assertThat(reread).isEqualTo(apiDocs());
        assertThat(reread.get("openapi").asString()).startsWith("3.1");
        assertThat(reread.at("/paths").propertyNames()).contains("/api/v1/auth/login", "/api/v1/me");
        // Test-only endpoints (S1.6 scoping probes) never reach the exported description or the TS client.
        assertThat(reread.at("/paths").propertyNames()).noneMatch(path -> path.startsWith("/api/v1/test-only"));
        assertThat(written).doesNotContain("test-only").doesNotContain("ScopedProbe");
    }

    @Test
    void canonicalFormSortsKeysAtEveryLevelAndKeepsArrayOrder() {
        JsonNode node = jsonMapper.readTree("{\"b\":{\"z\":1,\"a\":[3,{\"y\":0,\"x\":0},1]},\"a\":true}");

        assertThat(canonical(node)).isEqualTo("""
                        {
                          "a" : true,
                          "b" : {
                            "a" : [ 3, {
                              "x" : 0,
                              "y" : 0
                            }, 1 ],
                            "z" : 1
                          }
                        }
                        """);
    }

    /** Pretty-printed with recursively sorted keys, LF line endings and a trailing newline. */
    private String canonical(JsonNode spec) {
        String text =
                jsonMapper.writer().with(SerializationFeature.INDENT_OUTPUT).writeValueAsString(sorted(spec));
        return text.replace("\r\n", "\n") + "\n";
    }

    private JsonNode sorted(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> byKey = new TreeMap<>();
            node.properties().forEach(entry -> byKey.put(entry.getKey(), sorted(entry.getValue())));
            ObjectNode copy = jsonMapper.createObjectNode();
            byKey.forEach(copy::set);
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = jsonMapper.createArrayNode();
            node.forEach(element -> copy.add(sorted(element)));
            return copy;
        }
        return node;
    }
}
