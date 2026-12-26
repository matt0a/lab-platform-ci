package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.json.JsonMapper;

/**
 * The application context's mapper registers exactly the pinned Jackson modules of
 * {@code ReadAuditArchitectureTest.REGISTERED_JACKSON_MODULES} (main-application plan, section 5d, part (c), "a second
 * check reads the application context's mapper"; step M4.5b): a module can carry serializers or mix-ins that no type
 * rule sees. Read with {@code ObjectMapper.registeredModules()} (M4.1 item 14), on the context's {@link JsonMapper}
 * and on the mapper of every Jackson converter Spring MVC writes answers with.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReadAuditMapperModulesIT {

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private RequestMappingHandlerAdapter handlerAdapter;

    @Test
    void theContextMapperRegistersExactlyThePinnedModules() {
        assertThat(moduleNames(jsonMapper))
                .as("the context mapper's modules; a new one is reviewed onto REGISTERED_JACKSON_MODULES")
                .isEqualTo(ReadAuditArchitectureTest.REGISTERED_JACKSON_MODULES.keySet());
        assertThat(ReadAuditArchitectureTest.REGISTERED_JACKSON_MODULES.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    @Test
    void everyJacksonConverterOfSpringMvcUsesAMapperWithThePinnedModules() {
        int converters = 0;
        for (Object converter : handlerAdapter.getMessageConverters()) {
            if (converter instanceof JacksonJsonHttpMessageConverter jackson) {
                assertThat(moduleNames(jackson.getMapper()))
                        .isEqualTo(ReadAuditArchitectureTest.REGISTERED_JACKSON_MODULES.keySet());
                converters++;
            }
        }
        assertThat(converters)
                .as("Spring MVC writes JSON with a Jackson converter")
                .isPositive();
    }

    private static Set<String> moduleNames(tools.jackson.databind.ObjectMapper mapper) {
        Set<String> names = new TreeSet<>();
        for (JacksonModule module : mapper.registeredModules()) {
            names.add(module.getClass().getName());
        }
        return names;
    }
}
