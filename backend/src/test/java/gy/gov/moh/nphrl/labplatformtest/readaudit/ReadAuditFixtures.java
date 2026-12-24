package gy.gov.moh.nphrl.labplatformtest.readaudit;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonValue;
import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudit;
import gy.gov.moh.nphrl.labplatform.identity.ReadFilters;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatform.identity.ReadPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;
import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatform.shared.PatientIdentifier;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.stereotype.Controller;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.filter.CommonsRequestLoggingFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.support.HandlerMethodReturnValueHandler;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.JacksonSerializable;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.module.SimpleModule;

/**
 * Planted classes for {@code ReadAuditArchitectureTest} (main-application plan, section 5d, part (c): rules 2, 5 and 6
 * and the closed set of output paths; step M4.5b). Each must be refused, except the accepted controls. Never
 * instantiated and never in a context: they are read as classes by ArchUnit and by reflection.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and every class
 * nested in it out of a test's component scan, and {@code TestSourceStereotypesTest} accepts them, as for
 * {@code labplatformtest.web.WebFixtures}. The package is outside the application's scan.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ReadAuditFixtures {

    private ReadAuditFixtures() {}

    // ==== Answer records ====

    /** An identified record: a component carries {@code @PatientIdentifier}. */
    public record Identified(UUID id, @PatientIdentifier String accessionNo, String department)
            implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.SAMPLE;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }

        @Override
        public String toString() {
            return "Identified[" + id + "]";
        }
    }

    /** A record without any identifier. */
    public record Plain(UUID id, String department, int count) {}

    /** A page of identified records, as a list answer is written. */
    public record IdentifiedPage(List<Identified> items, String nextCursor) implements AuditedPage<Identified> {
        @Override
        public List<Identified> auditedItems() {
            return items;
        }
    }

    /** A page whose root holds a second identified record outside its items list. */
    public record PageWithASecondIdentified(List<Identified> items, Identified highlighted)
            implements AuditedPage<Identified> {
        @Override
        public List<Identified> auditedItems() {
            return items;
        }
    }

    /** A detail root whose component is another identified record. */
    public record Pair(UUID id, String department, Identified other) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.SAMPLE;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }
    }

    /** An enum whose {@code @JsonValue} returns an identified record. */
    public enum ValueEnum {
        ONE;

        @JsonValue
        public Identified value() {
            return new Identified(UUID.randomUUID(), "x", "serology");
        }
    }

    /** An enum written as a bean through its getters. */
    @JsonFormat(shape = JsonFormat.Shape.OBJECT)
    public enum ObjectEnum {
        ONE;

        public String getAccession() {
            return "x";
        }
    }

    /** A record that writes itself. */
    public record SelfWriting(UUID id) implements JacksonSerializable {
        @Override
        public void serialize(JsonGenerator generator, SerializationContext context) {}

        @Override
        public void serializeWithType(JsonGenerator generator, SerializationContext context, TypeSerializer type) {}
    }

    /** A record with a getter-like method that is not a component accessor. */
    public record WithGetter(UUID id) {
        public String getAccession() {
            return "x";
        }
    }

    /** A polymorphic type: Jackson writes the runtime subtype. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS)
    public interface Polymorphic {}

    /** A record whose component type carries {@code @JsonTypeInfo}. */
    public record HoldsPolymorphic(UUID id, Polymorphic value) {}

    /** An {@code Audited} nested inside another record. */
    public record HoldsAudited(UUID id, Audited<Identified> inner) {}

    // ==== Declared types and shapes (rule 2) ====

    @RestController
    public static class UnwrappedIdentified {
        @GetMapping("/a")
        public Identified read() {
            return null;
        }
    }

    @RestController
    public static class ListOfIdentified {
        @GetMapping("/a")
        public List<Identified> read() {
            return List.of();
        }
    }

    @RestController
    public static class DeclaredObject {
        @GetMapping("/a")
        public Object read() {
            return null;
        }
    }

    @RestController
    public static class MapKeyedByRecord {
        @GetMapping("/a")
        public Map<Plain, String> read() {
            return Map.of();
        }
    }

    @RestController
    public static class JsonValueEnumAnswer {
        @GetMapping("/a")
        public ValueEnum read() {
            return ValueEnum.ONE;
        }
    }

    @RestController
    public static class SelfWritingAnswer {
        @GetMapping("/a")
        public SelfWriting read() {
            return null;
        }
    }

    @RestController
    public static class GetterAnswer {
        @GetMapping("/a")
        public WithGetter read() {
            return null;
        }
    }

    @RestController
    public static class NestedAudited {
        @GetMapping("/a")
        public HoldsAudited read() {
            return null;
        }
    }

    @RestController
    public static class UnlistedBytes {
        @GetMapping("/a")
        public byte[] read() {
            return new byte[0];
        }
    }

    @RestController
    public static class DetailOfAPair {
        private final ReadAudit audit;

        public DetailOfAPair(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public Audited<Pair> read() {
            return audit.detail(ReadKind.SAMPLE_VIEWED, new Pair(UUID.randomUUID(), "serology", null));
        }
    }

    @RestController
    public static class ListWithASecondIdentified {
        private final ReadAudit audit;

        public ListWithASecondIdentified(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public Audited<PageWithASecondIdentified> read() {
            return audit.list(
                    ReadKind.RESULTS_LISTED,
                    "serology",
                    ReadFilters.NONE,
                    ReadPage.FIRST,
                    new PageWithASecondIdentified(List.of(), null));
        }
    }

    @RestController
    public static class ObjectShapedEnumAnswer {
        @GetMapping("/a")
        public ObjectEnum read() {
            return ObjectEnum.ONE;
        }
    }

    @RestController
    public static class GenericAnswer {
        @GetMapping("/a")
        public <T> T read() {
            return null;
        }
    }

    @RestController
    public static class PolymorphicComponent {
        @GetMapping("/a")
        public HoldsPolymorphic read() {
            return null;
        }
    }

    /** Declares an {@code Audited} answer but calls neither {@code detail} nor {@code list}. */
    @RestController
    public static class AuditedWithoutAnEntryPoint {
        @GetMapping("/a")
        public Audited<Identified> read() {
            return null;
        }
    }

    // ==== Handler selection, response-writing parameters ====

    @RestController
    public static class PlantedBase {
        @GetMapping("/b")
        public Plain base() {
            return null;
        }
    }

    /** An unannotated subclass of a controller, registered as a bean: Spring maps its own GET too. */
    public static class UnannotatedSubclass extends PlantedBase {
        @GetMapping("/c")
        public Identified added() {
            return null;
        }
    }

    /** An unannotated base class with a mapped GET. */
    public static class MappedBase {
        @GetMapping("/a")
        public Identified inherited() {
            return null;
        }
    }

    @RestController
    public static class InheritsFromABaseClass extends MappedBase {}

    /** An interface with a mapped default method. */
    public interface MappedDefault {
        @GetMapping("/a")
        default Identified inherited() {
            return null;
        }
    }

    @RestController
    public static class InheritsAnInterfaceDefault implements MappedDefault {}

    @Controller
    public static class ResponseBodyController {
        @GetMapping("/a")
        @ResponseBody
        public Identified read() {
            return null;
        }
    }

    @RestController
    public static class WritesToAnOutputStream {
        @GetMapping("/a")
        public void read(OutputStream output) {}
    }

    // ==== Other answer paths ====

    public static class RouterBeans {
        @Bean
        public RouterFunction<ServerResponse> routes() {
            return RouterFunctions.route().build();
        }
    }

    @Endpoint(id = "planted")
    public static class PlantedEndpoint {}

    public static class PlantedBodyAdvice implements ResponseBodyAdvice<Object> {
        @Override
        public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
            return true;
        }

        @Override
        public Object beforeBodyWrite(
                Object body,
                MethodParameter returnType,
                MediaType contentType,
                Class<? extends HttpMessageConverter<?>> selectedConverterType,
                ServerHttpRequest request,
                ServerHttpResponse response) {
            return body;
        }
    }

    public static class PlantedReturnValueHandler implements HandlerMethodReturnValueHandler {
        @Override
        public boolean supportsReturnType(MethodParameter returnType) {
            return true;
        }

        @Override
        public void handleReturnValue(
                Object value, MethodParameter type, ModelAndViewContainer container, NativeWebRequest request) {}
    }

    public static class ConverterBeans {
        @Bean
        public HttpMessageConverter<Object> converter() {
            return new JacksonJsonHttpMessageConverter();
        }
    }

    public static class PlantedMvcConfigurer implements WebMvcConfigurer {
        @Override
        public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {}
    }

    public static class MixInCustomizer {
        @Bean
        public JsonMapperBuilderCustomizer mixIns() {
            return builder -> builder.addMixIn(Plain.class, Object.class);
        }
    }

    public static class ModuleBeans {
        @Bean
        public JacksonModule module() {
            return new SimpleModule();
        }
    }

    public static class PlantedFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) {}
    }

    /** A class outside the reviewed list that writes the response itself. */
    public static class WritesTheResponse {
        public void write(HttpServletResponse response) throws IOException {
            response.getWriter().write("x");
        }
    }

    /** A lambda inside a planted bean method that writes the response. */
    public static class LambdaWriterBeans {
        @Bean
        public Supplier<Object> writer(HttpServletResponse response) {
            return () -> {
                try {
                    return response.getOutputStream();
                } catch (IOException failed) {
                    return null;
                }
            };
        }
    }

    // ==== Accepted controls ====

    /** Calls {@code detail} from a private helper. */
    @RestController
    public static class DetailThroughAHelper {
        private final ReadAudit audit;

        public DetailThroughAHelper(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public Audited<Identified> read() {
            return helper(new Identified(UUID.randomUUID(), "x", "serology"));
        }

        private Audited<Identified> helper(Identified body) {
            return audit.detail(ReadKind.SAMPLE_VIEWED, body);
        }
    }

    /** Calls {@code detail} inside a lambda. */
    @RestController
    public static class DetailInALambda {
        private final ReadAudit audit;

        public DetailInALambda(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public Audited<Identified> read() {
            Supplier<Audited<Identified>> later =
                    () -> audit.detail(ReadKind.SAMPLE_VIEWED, new Identified(UUID.randomUUID(), "x", "serology"));
            return later.get();
        }
    }

    /** A list answer of the accepted shape. */
    @RestController
    public static class ListOfTheAcceptedShape {
        private final ReadAudit audit;

        public ListOfTheAcceptedShape(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public Audited<IdentifiedPage> read() {
            return audit.list(
                    ReadKind.RESULTS_LISTED,
                    "serology",
                    ReadFilters.NONE,
                    ReadPage.FIRST,
                    new IdentifiedPage(List.of(), null));
        }
    }

    // ==== Rule 5: who builds a problem ====

    public static class BuildsAProblem {
        public ProblemDetail problem() {
            return ProblemDetail.forStatus(HttpStatus.CONFLICT);
        }
    }

    public static class PlantedProblemException extends ErrorResponseException {
        public PlantedProblemException() {
            super(HttpStatus.CONFLICT);
        }
    }

    /** A copy of {@code ExportProblems} with a second {@code setProperty} call. */
    public static class ExportProblemsCopy {
        public ErrorResponseException tooMany(int maxRows) {
            ProblemDetail problem = ProblemDetail.forStatus(HttpStatus.CONFLICT);
            problem.setProperty("maxRows", maxRows);
            problem.setProperty("second", maxRows);
            return new ErrorResponseException(HttpStatus.CONFLICT, problem, null);
        }
    }

    // ==== Rule 6: who wires answer writers ====

    /** Sets a lambda entry point. */
    public static class LambdaEntryPointConfiguration {
        public void configure(HttpSecurity http) throws Exception {
            http.exceptionHandling(handling ->
                    handling.authenticationEntryPoint((request, response, refused) -> response.sendError(401)));
        }
    }

    /** A copy of {@code SecurityConfiguration}'s six wiring calls and one more {@code addFilterBefore}. */
    public static class SecurityConfigurationCopy {
        public void configure(HttpSecurity http, ExceptionTranslationFilter filter) throws Exception {
            http.exceptionHandling(handling -> handling.authenticationEntryPoint(null)
                    .accessDeniedHandler(null)
                    .authenticationEntryPoint(null)
                    .accessDeniedHandler(null)
                    .authenticationEntryPoint(null));
            http.addFilterBefore(filter, UsernamePasswordAuthenticationFilter.class);
            http.addFilterBefore(filter, ExceptionTranslationFilter.class);
        }
    }

    public static class LambdaFilterBeans {
        @Bean
        public jakarta.servlet.Filter lambdaFilter() {
            return (request, response, chain) -> chain.doFilter(request, response);
        }
    }

    public static class PlantedInterceptor implements HandlerInterceptor {}

    public static class PlantedExceptionResolver implements HandlerExceptionResolver {
        @Override
        public ModelAndView resolveException(
                HttpServletRequest request, HttpServletResponse response, Object handler, Exception failure) {
            return null;
        }
    }

    /** Installs an {@code AuthenticationFailureHandler} through {@code withObjectPostProcessor}. */
    public static class PostProcessorConfiguration {
        public void configure(HttpSecurity http, AuthenticationFailureHandler failure) throws Exception {
            http.formLogin(login -> login.withObjectPostProcessor(
                    new org.springframework.security.config.ObjectPostProcessor<Object>() {
                        @Override
                        public <O> O postProcess(O object) {
                            return object;
                        }
                    }));
        }
    }

    public static class LoggingFilterBeans {
        @Bean
        public CommonsRequestLoggingFilter requestLogging() {
            return new CommonsRequestLoggingFilter();
        }
    }
}
