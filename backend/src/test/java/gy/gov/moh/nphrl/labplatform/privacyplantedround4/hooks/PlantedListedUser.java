package gy.gov.moh.nphrl.labplatform.privacyplantedround4.hooks;

import org.springframework.boot.http.converter.autoconfigure.ServerHttpMessageConvertersCustomizer;
import org.springframework.boot.jackson.JacksonMixin;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s rule over what changes the HTTP mapper (code review round 3 of unit
 * M4-C2, suggestion 3): a top-level class the test puts on its Jackson users' list, as a reviewed reader of JSON would
 * be, with hooks nested inside it that the list must NOT admit: a mapper customiser (the reviewer's example, a nested
 * {@code HttpDecimals} in a class such as {@code shared.ExactJson}), a module, a serializer, a Boot mix-in, a mapper bean
 * and a mapper-builder bean, and a converter customiser. The control reads a JSON tree only. None carries a Spring
 * stereotype; never instantiated or called.
 */
public final class PlantedListedUser {

    private PlantedListedUser() {}

    /** The reviewer's example: a customiser of Boot's HTTP mapper, nested in a listed class. */
    public static final class HttpDecimals implements JsonMapperBuilderCustomizer {

        @Override
        public void customize(JsonMapper.Builder builder) {
            // planted: would change what the HTTP layer writes
        }
    }

    /** A module (one found through META-INF/services, or a bean, is registered on Boot's mapper). */
    public static final class Decimals extends SimpleModule {}

    /** A serializer that writes any value as a number. */
    public static final class Writer extends ValueSerializer<Object> {

        @Override
        public void serialize(Object value, JsonGenerator generator, SerializationContext context) {
            generator.writeNumber(3);
        }
    }

    /** A Boot mix-in, registered on the HTTP mapper by Boot. */
    @JacksonMixin(Object.class)
    public abstract static class Mixin {}

    /** Beans that replace Boot's mapper or its builder. */
    public static final class Beans {

        private Beans() {}

        @Bean
        static JsonMapper mapper() {
            return JsonMapper.builder().build();
        }

        @Bean
        static JsonMapper.Builder builder() {
            return JsonMapper.builder();
        }
    }

    /** Adds a converter to the server's list. */
    public static final class Converters implements ServerHttpMessageConvertersCustomizer {

        @Override
        public void customize(org.springframework.http.converter.HttpMessageConverters.ServerBuilder builder) {
            // planted
        }
    }

    /** The control: reads a JSON tree, as the listed readers do. */
    public static final class ReadsTree {

        private ReadsTree() {}

        static boolean empty(JsonNode node) {
            return node.isEmpty();
        }
    }
}
