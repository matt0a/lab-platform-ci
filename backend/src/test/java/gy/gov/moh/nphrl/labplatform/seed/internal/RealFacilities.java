package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The facilities of the real configuration file ({@code src/main/resources/config/facilities.json}) by code, for unit
 * tests of the Microbiology generator without Spring (S3b.8), and with the seed's made-up ones added
 * ({@link #withMadeUp()}, D66). Ids are derived from the codes (the database gives each facility its own);
 * {@code MicroSeedIT} uses the stored ones.
 */
final class RealFacilities {

    private static final Path FILE = Path.of("src/main/resources/config/facilities.json");

    private RealFacilities() {}

    static Map<String, Facility> load() {
        JsonNode file;
        try {
            file = JsonMapper.builder().build().readTree(Files.readString(FILE));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Facility> byCode = new LinkedHashMap<>();
        for (JsonNode facility : file.path("facilities")) {
            String code = facility.path("code").asString();
            byCode.put(
                    code,
                    new Facility(
                            id(code),
                            code,
                            facility.path("name").asString(),
                            facility.path("region").intValue(),
                            facility.path("active").booleanValue()));
        }
        return byCode;
    }

    /**
     * The real facilities ({@link #load()}) and the seed's three made-up ones ({@code MicroSeedGenerator.MADE_UP},
     * D66), active, as the facility table holds them where the Microbiology seed has run.
     */
    static Map<String, Facility> withMadeUp() {
        Map<String, Facility> byCode = new LinkedHashMap<>(load());
        MicroSeedGenerator.MADE_UP.forEach(madeUp -> byCode.put(
                madeUp.code(), new Facility(id(madeUp.code()), madeUp.code(), madeUp.name(), madeUp.region(), true)));
        return byCode;
    }

    static UUID id(String code) {
        return UUID.nameUUIDFromBytes(("facility:" + code).getBytes(StandardCharsets.UTF_8));
    }
}
