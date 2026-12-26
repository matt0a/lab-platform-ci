package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.ControlLevel;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.NumericQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.QcTest;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.Side;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The QC configuration of the real department files ({@code src/main/resources/config}), as the config module
 * would return it, for unit tests of the generator without Spring. Test ids are derived from the codes.
 */
final class RealQcConfig {

    private static final Path CONFIG = Path.of("src/main/resources/config");

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private RealQcConfig() {}

    static List<QcTest> load() {
        List<QcTest> tests = new ArrayList<>();
        tests.addAll(department(SeededDepartments.HAEM_CHEM_CODE, SeededDepartments.HAEM_CHEM_ID));
        tests.addAll(department(SeededDepartments.SEROLOGY_CODE, SeededDepartments.SEROLOGY_ID));
        return tests;
    }

    static UUID testId(String code) {
        return UUID.nameUUIDFromBytes(("test:" + code).getBytes(StandardCharsets.UTF_8));
    }

    private static List<QcTest> department(String code, UUID id) {
        JsonNode file = read(CONFIG.resolve("departments/" + code + ".json"));
        List<QcTest> tests = new ArrayList<>();
        for (JsonNode qc : file.path("qc").path("tests")) {
            String test = qc.path("test").asString();
            // One branch per entry shape (S3.13 U4a3): levels, kit controls or limit controls; any other shape throws.
            if (qc.has("levels")) {
                JsonNode entry = testEntry(file, test);
                JsonNode value = read(CONFIG.resolve(entry.path("formSchema").asString() + ".schema.json"))
                        .path("properties")
                        .path(entry.path("valueField").asString());
                List<ControlLevel> levels = new ArrayList<>();
                qc.path("levels")
                        .forEach(level -> levels.add(new ControlLevel(
                                level.path("level").intValue(),
                                level.path("lot").asString(),
                                level.path("mean").decimalValue(),
                                level.path("sd").decimalValue())));
                tests.add(new NumericQc(
                        id,
                        code,
                        testId(test),
                        test,
                        value.path("x-unit").asString(),
                        value.path("x-decimals").intValue(),
                        RealResultForms.plausibleRange(value),
                        levels));
            } else if (qc.has("kitControls")) {
                List<KitControl> controls = new ArrayList<>();
                qc.path("kitControls")
                        .forEach(control -> controls.add(new KitControl(
                                control.path("name").asString(),
                                control.path("expected").asString())));
                tests.add(new KitQc(id, code, testId(test), test, controls));
            } else if (qc.has("limitControls")) {
                // As the config module's adapter: unit, decimals and range of the qualitative form's value field.
                JsonNode entry = testEntry(file, test);
                JsonNode value = read(CONFIG.resolve(entry.path("formSchema").asString() + ".schema.json"))
                        .path("properties")
                        .path(entry.path("valueField").asString());
                List<LimitControl> controls = new ArrayList<>();
                qc.path("limitControls").forEach(control -> {
                    if (control.has("below") == control.has("above")) {
                        throw new IllegalArgumentException("a limit control needs exactly one of below or above");
                    }
                    Side side = control.has("below") ? Side.BELOW : Side.ABOVE;
                    JsonNode limit = control.path(side == Side.BELOW ? "below" : "above");
                    controls.add(new LimitControl(
                            control.path("level").intValue(),
                            control.path("name").asString(),
                            control.path("lot").asString(),
                            side,
                            limit.decimalValue()));
                });
                controls.sort(Comparator.comparingInt(LimitControl::level));
                tests.add(new LimitQc(
                        id,
                        code,
                        testId(test),
                        test,
                        value.path("x-unit").asString(),
                        value.path("x-decimals").intValue(),
                        RealResultForms.plausibleRange(value),
                        controls));
            } else {
                throw new IllegalArgumentException(
                        "QC entry of " + test + " has no levels, kitControls or limitControls");
            }
        }
        return tests;
    }

    private static JsonNode testEntry(JsonNode file, String test) {
        for (JsonNode entry : file.path("tests")) {
            if (entry.path("code").asString().equals(test)) {
                return entry;
            }
        }
        throw new IllegalArgumentException("unknown test " + test);
    }

    private static JsonNode read(Path path) {
        try {
            return JSON.readTree(Files.readString(path));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
