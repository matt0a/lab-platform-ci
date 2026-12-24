package gy.gov.moh.nphrl.labplatform.privacyplantedround2.hooks;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s Jackson rule (code review round 2 of unit M4-C2; deny by
 * dependency since before round 3): a serializer, a mix-in registration, a mapper customiser, a mapper bean, and a class
 * that only reads JSON (round 2's control, refused unless reviewed since); and the control, a class that names only
 * Jackson's core. Never instantiated or called.
 */
public final class PlantedHooks {

    private PlantedHooks() {}

    /** Writes any value as the number 3. */
    public static final class Serializer extends ValueSerializer<Object> {

        @Override
        public void serialize(Object value, JsonGenerator generator, SerializationContext context) {
            generator.writeNumber(3);
        }
    }

    /** Registers a mix-in on a mapper it builds. */
    public static final class MixIn {

        private MixIn() {}

        static JsonMapper mapper() {
            return JsonMapper.builder().addMixIn(Object.class, Object.class).build();
        }
    }

    /** Customises Boot's mapper. */
    public static final class Customiser implements JsonMapperBuilderCustomizer {

        @Override
        public void customize(JsonMapper.Builder builder) {
            // planted: would change the HTTP mapper
        }
    }

    /** A mapper bean of its own (Boot would back off), which could show what the types do not say. */
    public static final class BuildsAMapperBean {

        private BuildsAMapperBean() {}

        @org.springframework.context.annotation.Bean
        static JsonMapper jsonMapper() {
            return JsonMapper.builder().build();
        }
    }

    /** The control: names only Jackson's core, never its data binding. */
    public static final class CatchesAJacksonError {

        private CatchesAJacksonError() {}

        static String message(tools.jackson.core.JacksonException problem) {
            return problem.getOriginalMessage();
        }
    }

    /** Reads JSON only, as the configuration readers do: refused unless reviewed since before round 3. */
    public static final class ReadsJson {

        private ReadsJson() {}

        static JsonNode read(String text) {
            return JsonMapper.builder().build().readTree(text);
        }
    }
}
