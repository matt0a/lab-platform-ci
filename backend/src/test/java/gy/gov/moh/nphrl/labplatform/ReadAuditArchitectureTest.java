package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.PlantedAuditedConstruction;
import gy.gov.moh.nphrl.labplatform.identity.ReadAuditExempt;
import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatform.shared.PatientIdentifier;
import gy.gov.moh.nphrl.labplatform.testsupport.MainOutput;
import gy.gov.moh.nphrl.labplatformtest.readaudit.HandlerFixtures;
import gy.gov.moh.nphrl.labplatformtest.readaudit.IdentifierFixtures;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures;
import java.io.OutputStream;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The rules that keep an answer carrying a patient identifier from leaving unaudited, on the DECLARED answer types and
 * on the paths an answer can take (main-application plan, section 5d, part (c): rule 2, the closed set of output
 * paths, rule 5, rule 6, step M4.5b; rules 1 and 4, step M4.6). ArchUnit reads the code (calls, lambdas attributed to
 * their enclosing method, inheritance); reflection reads the generic types and annotations. Every rule runs on today's
 * main code (green) and on the planted classes of {@code labplatformtest.readaudit.ReadAuditFixtures} and
 * {@code IdentifierFixtures} (red), imported as a whole tree.
 *
 * <ul>
 *   <li><b>Rule 1.</b> A field or record component named like a patient identifier ({@link #NAMING_NET}, with
 *       underscores removed, and a {@code @JsonProperty} name on the field or the accessor read too) carries
 *       {@code @PatientIdentifier} unless it is on {@link #NAMING_NET_ALLOW_LIST}; a record with an annotated component
 *       implements {@code AuditedRecord}; every record with a net-caught or annotated component prints none of their
 *       text values in {@code toString()} (unless on {@link #TO_STRING_REVIEWED}); an {@code AuditedPage}'s
 *       {@code auditedItems()} is its own list, checked with one element in it.
 *       The audit-fact half (the facts equal what the context's mapper writes) is {@code ReadAuditFactsIT}.
 *   <li><b>Rule 4.</b> An {@code Audited} is held by no field, returned only by {@code ReadAudit}'s entry points and
 *       the controllers, named by no other class (but {@code AuditedOpenApi}'s class literal), built only by
 *       {@code ReadAudit}, bound by no handler parameter; only controllers call {@code detail}, {@code list} and
 *       {@code denied}; only {@code ReadAudit} builds a {@code ReadAudited}; every reflective call of
 *       {@link #BANNED_REFLECTION} is on {@link #REFLECTION_ALLOW_LIST}.
 *   <li><b>Rule 3</b> (the identified view of M3.8's list) is M4.7's, after M3: its hook is
 *       {@link #IDENTIFIED_VIEW_ANSWERS}, empty until then.
 *   <li><b>Rule 2.</b> The web classes are those of {@code WebArchitectureTest}'s definition (checked against Spring's
 *       own selection); their handlers are computed by type as Spring registers them ({@link #handlers}): every
 *       declaration of the class's whole hierarchy (inherited, default and static methods; bridges skipped) that carries
 *       {@code @RequestMapping}, {@code @HttpExchange} or {@code @ExceptionHandler}, directly or as a meta-annotation,
 *       on itself or on a declaration it overrides, on a controller and on an advice alike. No ban of
 *       {@code WebArchitectureTest} is relied on for the handler set. {@code @ModelAttribute} and {@code @InitBinder}
 *       methods (banned there) are not answers: what they return goes into the model or the binder, never into a body.
 *       Each handler is keyed by its class, name and parameter types ({@link #site}), so a reviewed entry admits one
 *       method. Each declared answer type is walked (generic arguments,
 *       record components, arrays, collections, map keys and values, {@code Optional}, {@code ResponseEntity},
 *       {@code HttpEntity}, and inside {@code Audited}). What is ADMITTED is stated: JDK scalars of {@link #SCALARS},
 *       enums and records with no Jackson annotation outside {@link #ADMITTED_JACKSON_ANNOTATIONS}, the JDK collections
 *       of {@link #COLLECTIONS}, maps keyed by {@link #MAP_KEYS}; everything else is a finding unless it is on
 *       {@link #REVIEWED_ANSWER_TYPES} at exactly that place, with its reason. A type that cannot be resolved (a type
 *       variable, a wildcard, a raw generic) is a finding, never skipped. A record carrying a {@code @PatientIdentifier}
 *       component is reached only inside an {@code Audited} (or on a {@code @ReadAuditExempt} handler of
 *       {@link #READ_AUDIT_EXEMPT_ALLOW_LIST}), in the shape its entry point vouches for. A component the naming net
 *       catches without {@code @PatientIdentifier} (a field of {@link #NAMING_NET_ALLOW_LIST}) may not be reached by a
 *       declared answer at all. A bare text body ({@code String} or another {@code CharSequence}), or a root array or
 *       JDK collection of text ({@code String[]}, {@code List<String>}, {@code Set<String>}), is refused unless on
 *       {@link #TEXT_ANSWERS_ALLOW_LIST}.
 *       <b>What it cannot see:</b> the content of a scalar. A text inside a record or a collection below the root, or a
 *       {@code Map<String, String>}'s keys and values, is admitted as text: an identifier put there under another name
 *       (or serialised into the text by hand) is held by review only, as is a component holding an identifier under a
 *       name the net does not catch. Nor the free text handed to a problem: a detail or title passed to
 *       {@code Problems.notFound}, {@code conflict} or {@code invalid}, or a message in a {@code Problems.FieldError},
 *       could carry an identifier into a 404, 409 or 400 with no audit record; rule 5 limits who builds a problem and
 *       which properties it carries, not the words (privacy review, round 2, note 1: a rule on those arguments was not
 *       built, see M4.6's evidence, section 9; the open work is register item 119 in {@code docs/DEFERRED.md}).
 *       <b>Generic overrides.</b> "A declaration it overrides" is matched by name and erased parameter types: an override
 *       of a generic declaration ({@code C.save(Foo)} over {@code B<T>.save(T)}) is not linked to it, so its own
 *       narrowed return is not walked; the generic declaration is, and its type variable is refused.
 *       {@code springSelectsNoHandlerRule2Misses} holds Spring's own selection against this set, generic-aware.
 *   <li><b>Output paths</b> (a), (b) and (c): who may write the response directly, who may implement or return an
 *       answer-writing type, who may wire one into a chain (rule 6), each closed by type over the whole hierarchy.
 *   <li><b>Rule 5.</b> Who may build a problem, and who may add properties to one, with pinned counts.
 * </ul>
 *
 * The context mapper's registered modules (the pinned {@link #REGISTERED_JACKSON_MODULES}) are checked by
 * {@code ReadAuditMapperModulesIT}, which has the application context this test does not start.
 */
class ReadAuditArchitectureTest {

    // ==== The imports ====

    /** Every class of the main output folder. */
    static final JavaClasses PRODUCTION = MainOutput.importAll();

    static final String FIXTURE_TREE = "gy.gov.moh.nphrl.labplatformtest.readaudit";

    /** The planted tree, imported whole, so that each fixture's supertypes and enclosed classes are read with it. */
    static final JavaClasses FIXTURES = new ClassFileImporter().importPackages(FIXTURE_TREE);

    // ==== Names ====

    private static final String APP = "gy.gov.moh.nphrl.labplatform.";
    private static final String READ_AUDIT = APP + "identity.ReadAudit";
    private static final String EXPORT_CONTROLLER = APP + "exports.internal.ExportController";
    private static final String S = "java.lang.String";
    private static final String EXPORT_RESULTS = EXPORT_CONTROLLER + "#exportResults(" + S + "," + S + "," + S + "," + S
            + "," + S + "," + S + ",jakarta.servlet.http.HttpServletResponse)";
    private static final String SECURITY_CONFIGURATION = APP + "identity.internal.SecurityConfiguration";
    private static final String ACCESS_CONTEXT_FILTER = APP + "identity.internal.AccessContextFilter";
    private static final String ENTRY_POINT = APP + "identity.internal.ProblemDetailsAuthenticationEntryPoint";
    private static final String DENIED_HANDLER = APP + "identity.internal.ProblemDetailsAccessDeniedHandler";

    // ==== Rule 2: what a declared answer may be ====

    /** The scalars Jackson writes as one value: admitted leaves. */
    static final Map<Class<?>, String> SCALARS = Map.ofEntries(
            Map.entry(boolean.class, "primitive"),
            Map.entry(int.class, "primitive"),
            Map.entry(long.class, "primitive"),
            Map.entry(double.class, "primitive"),
            Map.entry(short.class, "primitive"),
            Map.entry(float.class, "primitive"),
            Map.entry(Boolean.class, "boxed primitive"),
            Map.entry(Integer.class, "boxed primitive"),
            Map.entry(Long.class, "boxed primitive"),
            Map.entry(Double.class, "boxed primitive"),
            Map.entry(Short.class, "boxed primitive"),
            Map.entry(Float.class, "boxed primitive"),
            Map.entry(String.class, "text"),
            Map.entry(UUID.class, "an id"),
            Map.entry(BigDecimal.class, "a number"),
            Map.entry(BigInteger.class, "a number"),
            Map.entry(Instant.class, "a time"),
            Map.entry(OffsetDateTime.class, "a time"),
            Map.entry(LocalDate.class, "a date"),
            Map.entry(LocalDateTime.class, "a date and time"),
            Map.entry(LocalTime.class, "a time of day"),
            Map.entry(Duration.class, "a duration"));

    /** The JDK collections whose element (or value) is walked. Any other interface is a finding. */
    static final Set<Class<?>> COLLECTIONS =
            Set.of(List.class, Set.class, Collection.class, SortedSet.class, NavigableSet.class);

    static final Set<Class<?>> MAPS = Set.of(Map.class, SortedMap.class, NavigableMap.class);

    /** Map keys Jackson writes as a plain text (enums too, when they are admitted leaves). */
    static final Set<Class<?>> MAP_KEYS = Set.of(String.class, UUID.class, Integer.class, Long.class, LocalDate.class);

    /**
     * The Jackson annotations an answer type may carry, with where: every other Jackson annotation (a
     * {@code @JacksonAnnotationsInside} bundle included) on a walked type, anywhere in its hierarchy, is a finding.
     */
    static final Map<String, String> ADMITTED_JACKSON_ANNOTATIONS = Map.of(
            JsonInclude.class.getName(),
            "anywhere: it only leaves values out (NotificationResponse's component, NON_NULL)",
            JsonProperty.class.getName(),
            "on an enum constant or a record component only: it renames the constant's text or the component's"
                    + " property (ApiLimitSide's below and above); on any other member it would add a property");

    /**
     * Declared types the walk does not accept, admitted at exactly that place (site, then the type) with the reason it
     * can carry no patient identifier (or is served only inside an audited answer).
     */
    static final Map<String, String> REVIEWED_ANSWER_TYPES = Map.ofEntries(
            Map.entry(
                    APP + "shared.internal.ApiExceptionHandler#handleException(java.lang.Exception,"
                            + "org.springframework.web.context.request.WebRequest) : java.lang.Object",
                    "the problems of the classes of PROBLEM_MAKERS (rule 5 holds who builds them and what they"
                            + " carry); declared ResponseEntity<Object> by Spring's ResponseEntityExceptionHandler"),
            Map.entry(
                    APP
                            + "config.internal.DepartmentController$FormSchemaResponse.schema : tools.jackson.databind.JsonNode",
                    "the department's form definition from the packaged configuration: no patient data"),
            Map.entry(
                    APP
                            + "config.internal.DepartmentController$FormSchemaResponse.ui : tools.jackson.databind.JsonNode",
                    "the department's form layout from the packaged configuration: no patient data"),
            Map.entry(
                    APP + "results.internal.ResultResponse.attributes : tools.jackson.databind.JsonNode",
                    "the result's fields as entered, validated by the form's JSON Schema (one free-text comment of"
                            + " at most 500 characters); served only inside ResultResponse, which carries"
                            + " @PatientIdentifier (M4.6): as an Audited answer by the two reads, and by the exempt"
                            + " create to its own caller"));

    /**
     * Handlers whose answer is bare text (a {@code String} or another {@code CharSequence}, as the body or as a
     * top-level {@code ResponseEntity}'s body), with the reason it carries no identifier (privacy review, finding 3): no
     * rule reads what a text holds, so each is reviewed by its key. Empty: no handler of today answers text (the rule's
     * own reading over every handler).
     */
    static final Map<String, String> TEXT_ANSWERS_ALLOW_LIST = Map.of();

    /** Handlers that write their answer themselves (streamed), with the reason it carries no identifier. */
    static final Map<String, String> STREAMED_ANSWERS_ALLOW_LIST = Map.of(
            EXPORT_RESULTS,
            "the export files (CSV, Excel, PDF summary): de-identified rows, no patient code or accession number,"
                    + " written through the HttpServletResponse parameter; every file is audited (EXPORT_CREATED)");

    /** The reason of both creates, as their {@code @ReadAuditExempt} gives it (section 5d, (a), "Creates"). */
    private static final String CREATE_EXEMPT = "a create answers the record its caller has just saved, and a replay"
            + " returns the stored answer only to the caller who made it (IdempotentCreates); it reads no record of"
            + " anyone else";

    /** Handlers answering an identified record without a read audit, with the reason their annotation gives (M4.6). */
    static final Map<String, String> READ_AUDIT_EXEMPT_ALLOW_LIST = Map.of(
            APP + "accessioning.internal.SampleController#createSample(java.lang.String,java.io.InputStream)",
            CREATE_EXEMPT,
            APP + "results.internal.ResultController#createResult(java.lang.String,java.io.InputStream)",
            CREATE_EXEMPT);

    // ==== Output paths and rule 6 ====

    /** The main classes that write an answer outside Spring's converters, implement a writer, or wire one in. */
    static final Map<String, String> OUTPUT_PATHS_REVIEWED = Map.of(
            ACCESS_CONTEXT_FILTER,
            "writes, only when an access scope leaked onto the request thread, a fixed 500 problem body with no"
                    + " identifier",
            ENTRY_POINT,
            "writes the fixed 401 problem body",
            DENIED_HANDLER,
            "writes the fixed 403 problem body",
            SECURITY_CONFIGURATION,
            "wires the two problem writers and the filter into the default chain, and a status-only"
                    + " HttpStatusEntryPoint(NOT_FOUND) and a status-only lambda AccessDeniedHandler into the"
                    + " actuator chain");

    /** Rule 6: the wiring calls each class makes, pinned. */
    static final Map<String, Integer> WIRING_CALLS = Map.of(SECURITY_CONFIGURATION, 6);

    /** The answer-writing types of (b). */
    static final List<String> WRITER_TYPES = List.of(
            "org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice",
            "org.springframework.web.method.support.HandlerMethodReturnValueHandler",
            "org.springframework.http.converter.HttpMessageConverter",
            "org.springframework.web.servlet.config.annotation.WebMvcConfigurer",
            "org.springframework.web.servlet.HandlerInterceptor",
            "org.springframework.web.servlet.HandlerExceptionResolver",
            "org.springframework.web.HttpRequestHandler",
            "org.springframework.web.servlet.mvc.Controller",
            "org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer",
            "tools.jackson.databind.JacksonModule",
            "jakarta.servlet.Filter",
            "jakarta.servlet.Servlet",
            "org.springframework.boot.web.servlet.FilterRegistrationBean",
            "org.springframework.boot.web.servlet.ServletRegistrationBean",
            "org.springframework.boot.webmvc.error.ErrorAttributes",
            "org.springframework.boot.webmvc.error.ErrorController",
            "org.springframework.security.web.AuthenticationEntryPoint",
            "org.springframework.security.web.access.AccessDeniedHandler",
            "org.springframework.security.web.authentication.AuthenticationFailureHandler",
            "org.springframework.security.web.authentication.AuthenticationSuccessHandler",
            "org.springframework.security.web.authentication.logout.LogoutSuccessHandler",
            "org.springframework.security.web.firewall.RequestRejectedHandler",
            // Privacy review, round 2, note 8: a view renders the model into the body.
            "org.springframework.web.servlet.View",
            "org.springframework.web.servlet.ViewResolver",
            "org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver");

    /** Class annotations refused like the writer types ({@code @JsonMixin} is {@code @JacksonMixin} in Boot 4). */
    static final List<String> WRITER_ANNOTATIONS = List.of(
            "org.springframework.boot.jackson.JacksonComponent", "org.springframework.boot.jackson.JacksonMixin");

    /** Answers outside handler methods: refused everywhere. */
    static final List<String> HANDLER_FUNCTION_TYPES = List.of(
            "org.springframework.web.servlet.function.RouterFunction",
            "org.springframework.web.servlet.function.HandlerFunction");

    static final List<String> ENDPOINT_ANNOTATIONS = List.of(
            "org.springframework.boot.actuate.endpoint.annotation.Endpoint",
            "org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint",
            "org.springframework.boot.actuate.endpoint.web.annotation.EndpointWebExtension",
            "org.springframework.boot.actuate.endpoint.web.annotation.ControllerEndpoint",
            "org.springframework.boot.actuate.endpoint.web.annotation.RestControllerEndpoint");

    // ==== Rule 5 ====

    /** The classes that may build a problem, with what their problems carry beyond the standard fields. */
    static final Map<String, String> PROBLEM_MAKERS = Map.ofEntries(
            Map.entry(APP + "shared.internal.ApiExceptionHandler", "Spring MVC's own refusals; a fixed 404"),
            Map.entry(APP + "shared.Problems", "errors: Problems.FieldError(field, message), fixed texts"),
            Map.entry(APP + "shared.RecordBusyException", "fixed texts, Retry-After"),
            Map.entry(APP + "identity.internal.LoginProblems", "errors: Problems.FieldError, fixed texts"),
            Map.entry(APP + "config.internal.DepartmentConfigService", "errors: one map of two fixed texts"),
            Map.entry(APP + "exports.internal.ExportProblems", "maxRows: an integer"),
            // Main-application plan 5c (c), S5.10: the upload's answers.
            Map.entry(
                    APP + "imports.internal.ImportProblems",
                    "type /problems/<name> and fixed texts; code: a reader refusal code from a fixed set, or"
                            + " TEST_RETIRED"),
            Map.entry(APP + "analytics.StatisticsPreparingException", "fixed texts"),
            Map.entry(APP + "qc.QcPreparingException", "fixed texts"),
            Map.entry(APP + "qc.internal.QcLockTimeoutException", "fixed texts"),
            Map.entry(APP + "qc.internal.QcStaleVersionException", "fixed texts"),
            // Found by the type rule in M4.5b's first task (the plan's ten came from a text search for problem types
            // only): these construct one of the makers above, passing at most a retry-after duration, so their
            // problem is that maker's fixed one.
            Map.entry(APP + "shared.EntryTransactions", "constructs RecordBusyException()"),
            Map.entry(APP + "analytics.RollupReadiness", "constructs StatisticsPreparingException(retry-after)"),
            Map.entry(APP + "analytics.internal.QcMetricsJdbc", "constructs QcPreparingException(retry-after)"),
            Map.entry(APP + "qc.QcReadiness", "constructs QcPreparingException(retry-after)"),
            Map.entry(APP + "qc.internal.QcSnapshotGuard", "constructs QcPreparingException(retry-after)"),
            Map.entry(
                    APP + "qc.internal.QcEntryTransactions",
                    "constructs QcStaleVersionException() and QcLockTimeoutException()"),
            Map.entry(APP + "qc.internal.QcEvaluationService", "constructs QcStaleVersionException()"),
            Map.entry(APP + "qc.internal.QcTestLock", "constructs QcLockTimeoutException()"));

    /** {@code ProblemDetail.setProperty}/{@code setProperties} call sites per class, pinned. */
    static final Map<String, Integer> PROBLEM_PROPERTY_CALLS = Map.of(
            APP + "shared.Problems", 3,
            APP + "identity.internal.LoginProblems", 2,
            APP + "config.internal.DepartmentConfigService", 1,
            APP + "exports.internal.ExportProblems", 1,
            APP + "imports.internal.ImportProblems", 2);

    static final List<String> PROBLEM_TYPES =
            List.of("org.springframework.web.ErrorResponse", "org.springframework.http.ProblemDetail");

    // ==== Rule 1: the naming net and what an identified record must be (M4.6) ====

    /**
     * A record component or field named like a patient identifier (section 5d, (c), rule 1); matched against the name
     * with underscores removed and against a {@code @JsonProperty} name too ({@link #netCatches}).
     */
    static final Pattern NAMING_NET = Pattern.compile("(?i).*(accession|patient|puid|surname|givenname|firstname"
            + "|lastname|fullname|dateofbirth|birthdate|dob|phone|address|nationalid|mrn|labnumber|barcode"
            + "|samplenumber|samplecode|specimennumber|specimencode).*");

    /**
     * Main-code fields the naming net matches that carry no {@code @PatientIdentifier}, by {@code class.field}, each
     * with its reason (M4.6's first task; section 5d, (c): a constant, a log scrubber's pattern, a service's working
     * collection and a request record go here; an entity field and an answer component get the annotation).
     */
    static final Map<String, String> NAMING_NET_ALLOW_LIST = Map.ofEntries(
            // Request records: they take the value from the caller and never answer it back.
            Map.entry(
                    APP + "accessioning.internal.LookupSampleRequest.accessionNo",
                    "a request record: the number the caller sent, read to find the sample, never answered back"),
            Map.entry(
                    APP + "accessioning.internal.RegisterSampleRequest.accessionNo",
                    "a request record: the number the caller supplies, never answered back from here"),
            Map.entry(
                    APP + "accessioning.internal.RegisterSampleRequest.patientCode",
                    "a request record: the code the caller supplies, never answered back from here"),
            Map.entry(
                    APP + "results.internal.EnterResultRequest.accessionNo",
                    "a request record: the number of the sample the caller enters a result for, never answered back"
                            + " from here"),
            // Constants and patterns.
            Map.entry(
                    APP + "accessioning.internal.Sample.ACCESSION_NO",
                    "a constant: the pattern an accession number must match, holds no number"),
            Map.entry(
                    APP + "accessioning.internal.Patient.PATIENT_CODE",
                    "a constant: the pattern a patient code must match, holds no code"),
            Map.entry(
                    APP + "accessioning.internal.SampleService.PATIENT_CODE_ATTEMPTS",
                    "a constant: how many generated codes are tried, a number"),
            Map.entry(
                    APP + "shared.logging.IdentifierScrubber.ACCESSION_NUMBER",
                    "a log scrubber's constant: the fixed text that replaces an accession number in a log line"),
            Map.entry(
                    APP + "shared.logging.IdentifierScrubber.ACCESSION_NUMBER_SHAPE",
                    "a log scrubber's pattern: the shape of an accession number, holds no number"),
            Map.entry(
                    APP + "shared.logging.IdentifierScrubber.PATIENT_CODE",
                    "a log scrubber's constant: the fixed text that replaces a patient code in a log line"),
            Map.entry(
                    APP + "shared.logging.IdentifierScrubber.PATIENT_CODE_SHAPE",
                    "a log scrubber's pattern: the shape of a patient code, holds no code"),
            Map.entry(
                    APP + "shared.logging.IdentifierScrubber$Span.accession",
                    "a log scrubber's working record: whether a found span is an accession number (a boolean)"),
            // Working values of services.
            Map.entry(
                    APP + "accessioning.internal.SampleService.patientCodes",
                    "a service's collaborator: the generator of new patient codes, holds no code"),
            Map.entry(
                    APP + "accessioning.SampleLookup$SampleRef.accessionNo",
                    "a working record between modules (accessioning's public API to results): the sample a result is"
                            + " entered for. Not annotated, because an identified record must implement AuditedRecord,"
                            + " whose department code it does not hold. It can never be answered: rule 2 refuses any"
                            + " declared answer that reaches a net-caught component without @PatientIdentifier, inside"
                            + " an Audited or outside one; and rule 1 holds its toString() to print no accession number"
                            + " (its override prints the id and the department id only)"),
            Map.entry(
                    APP + "accessioning.SampleLookup$SampleRef.patientSex",
                    "the same working record: the patient's sex (F, M or U), which identifies no one, for the"
                            + " reference ranges"),
            // The widened net (privacy review, round 1, note 4): fields named after the patient that hold no
            // identifier.
            Map.entry(
                    APP + "accessioning.internal.Sample.patientId",
                    "the entity's reference to its patient row: an internal key generated by the platform, never a"
                            + " patient code"),
            Map.entry(
                    APP + "accessioning.SampleRegistered.patientId",
                    "the event's key of the patient row, never the code; but a pseudonymous key that links one"
                            + " patient's samples across departments. It is written to the SAMPLE_REGISTERED audit"
                            + " row's diff and served nowhere today (the audit page shows no diff). That no audit output"
                            + " shows a diff or an entity-linking id is register item 118, for step M4.18"),
            Map.entry(
                    APP + "accessioning.SampleRegistered.patientCreated",
                    "the event's flag that the patient row was new (a boolean)"),
            Map.entry(
                    APP + "accessioning.internal.SampleService.patients",
                    "a service's collaborator: the patient repository, holds no code"),
            Map.entry(
                    APP + "accessioning.internal.SampleService.patientMismatches",
                    "a service's counter of refused patient details (a metric without tags), holds no code"),
            Map.entry(
                    APP + "accessioning.internal.SampleService.PATIENT_MISMATCH_TITLE",
                    "a constant: the fixed title of the conflict problem, holds no code"),
            Map.entry(
                    APP + "accessioning.internal.SampleService.PATIENT_MISMATCH_DETAIL",
                    "a constant: the fixed detail of the conflict problem, holds no code"),
            // The dev seed: synthetic rows written straight to the database; the seed has no controller.
            Map.entry(
                    APP + "seed.internal.ClinicalSeedData$Patient.patientCode",
                    "the dev seed's working record: a synthetic code inserted with plain SQL, never answered"),
            Map.entry(
                    APP + "seed.internal.ClinicalSeedData$Sample.accessionNo",
                    "the dev seed's working record: a synthetic number inserted with plain SQL, never answered"),
            Map.entry(
                    APP + "seed.internal.MicroSeedData$MicroSample.accessionNo",
                    "the dev seed's working record: a synthetic number inserted with plain SQL, never answered"),
            Map.entry(
                    APP + "seed.internal.ClinicalSeedGenerator.ACCESSION_SEQUENCE_START",
                    "the dev seed's constant: the first sequence number of its synthetic accession numbers"),
            Map.entry(
                    APP + "seed.internal.MicroSeedGenerator.ACCESSION_SEQUENCE_START",
                    "the dev seed's constant: the first sequence number of its synthetic accession numbers"),
            Map.entry(
                    APP + "seed.internal.SeedJdbc.ADVANCE_ACCESSION_COUNTER",
                    "the dev seed's constant: the SQL that moves the accession counter on, holds no number"),
            Map.entry(
                    APP + "seed.internal.SeedJdbc.ACCESSION_COUNTER_TYPES",
                    "the dev seed's constant: the JDBC types of that SQL's parameters"),
            Map.entry(
                    APP + "seed.internal.ClinicalSeedData.patients",
                    "the dev seed's working collection of synthetic patient records"),
            Map.entry(
                    APP + "seed.internal.MicroSeedData.patients",
                    "the dev seed's working collection of synthetic patient records"),
            Map.entry(
                    APP + "seed.internal.ClinicalSeedData$Sample.patientId",
                    "the dev seed's working record: the internal key of the synthetic patient row"),
            Map.entry(
                    APP + "seed.internal.MicroSeedData$MicroSample.patientId",
                    "the dev seed's working record: the internal key of the synthetic patient row"),
            Map.entry(
                    APP + "seed.internal.SeedJdbc$SeedTable.PATIENT",
                    "the dev seed's enum constant naming the patient table"),
            Map.entry(
                    APP + "seed.internal.SeedJdbc.PATIENT_TYPES",
                    "the dev seed's constant: the JDBC types of the patient insert's parameters"),
            Map.entry(
                    APP + "seed.internal.SeedJdbc.INSERT_PATIENT",
                    "the dev seed's constant: the SQL of the patient insert, holds no code"),
            // Stage 5, loads of results from files (S5.3, S5.4; unit S5-U2).
            Map.entry(
                    APP + "imports.internal.ImportRowJdbc$StagedRow.accessionNo",
                    "a persistence record of a staged row (import_row): the accession number read from the uploaded"
                            + " file, kept only when it named a sample of the load's department, written to and read"
                            + " from the table. Not annotated, as SampleLookup$SampleRef: an identified record must"
                            + " implement AuditedRecord, whose id and department code a staged row (keyed by its load"
                            + " and row number) does not hold. It can never be answered: rule 2 refuses any declared"
                            + " answer that reaches a net-caught component without @PatientIdentifier; and rule 1 holds"
                            + " its toString() to print no accession number (its override prints the row number and the"
                            + " class only). The preview of staged rows (S5.11) answers them through an identified answer"
                            + " record of its own, audited before its answer"),
            Map.entry(
                    APP + "config.ImportProfiles$ColumnType.ACCESSION_NO",
                    "an enum constant: the type of a profile column that holds the accession number; it names the"
                            + " column, holds no number"),
            Map.entry(
                    APP + "config.internal.ImportProfileReader.ACCESSION_NO",
                    "a constant: the header and field name accession_no of the profiles' first column, holds no"
                            + " number"),
            // Stage 5, the validation of a load's rows (S5.7; unit S5-U3).
            Map.entry(
                    APP + "imports.internal.RowValidator.ACCESSION_NO",
                    "a constant: the field name accession_no under which a row problem of the accession number is"
                            + " recorded, holds no number"),
            Map.entry(
                    APP + "imports.internal.RowValidator$Candidate.accessionNo",
                    "a working record of the row validation: the well-formed accession number read from the"
                            + " uploaded file, held only until the department's samples are looked up. Not annotated,"
                            + " as SampleLookup$SampleRef: an identified record must implement AuditedRecord, whose id"
                            + " and department code a candidate row (keyed by its row number) does not hold. It can"
                            + " never be answered: rule 2 refuses any declared answer that reaches a net-caught"
                            + " component without @PatientIdentifier; and rule 1 holds its toString() to print no"
                            + " accession number (its override prints the row number, the field names and the"
                            + " problems only)"));

    /** The data generator's package: the only one whose records {@link #TO_STRING_REVIEWED} may hold (round 2). */
    static final String SEED_PACKAGE = APP + "seed.";

    private static final String SEED_RECORD = "the dev seed's working record of synthetic values (profiles dev, demo"
            + " and ci only), written with plain SQL; no class that uses it logs anything (the seed's seven classes"
            + " that name the record types hold no log call), so its generated toString() is printed nowhere";

    /**
     * The reason for the seed's two collections of synthetic rows (privacy review of unit S5-U3, note 2: rule 1 now
     * fills a net-caught list with a marker, so their {@code patients} list is seen in the generated
     * {@code toString()}). Checked on 25 Dec 2026 by reading, in the seed's package, {@code ClinicalSeedGenerator},
     * {@code ClinicalSeed}, {@code MicroSeedGenerator}, {@code MicroSeed}, {@code SeedJdbc}, {@code SyntheticSeeder},
     * {@code SyntheticSeedRunner}, {@code QcSeed}, {@code MadeUpFacilitiesSeed}, {@code ImportsSeedComponent},
     * {@code PlantedCorrectiveActions} and {@code SeedUsers}.
     */
    private static final String SEED_COLLECTION = "the dev seed's working collection of synthetic rows (profiles dev,"
            + " demo and ci only), held in memory while the seed runs: built by ClinicalSeedGenerator or"
            + " MicroSeedGenerator and held by ClinicalSeed or MicroSeed, which pass its lists to SeedJdbc's batch"
            + " inserts and report their sizes; none of these logs it, puts it into text or into an exception message"
            + " (SeedJdbc names only the nested row records; SyntheticSeeder has two log calls, the completion line"
            + " with the elapsed time, the anchor, the random seed, the cutoff and each component's row counts, and"
            + " the fixed CLASS_B_REFUSED text, and neither prints a record), and it is never answered, so its"
            + " generated toString() is printed nowhere";

    /**
     * Records with a net-caught component whose generated {@code toString()} prints it, each with why that is reviewed
     * rather than changed (privacy review, round 1, note 5: every such record is held to a safe {@code toString()}
     * unless it is here). Only records on the allow-list's side may be listed: an identified record never.
     */
    static final Map<String, String> TO_STRING_REVIEWED = Map.of(
            APP + "seed.internal.ClinicalSeedData",
            SEED_COLLECTION,
            APP + "seed.internal.ClinicalSeedData$Patient",
            SEED_RECORD,
            APP + "seed.internal.ClinicalSeedData$Sample",
            SEED_RECORD,
            APP + "seed.internal.MicroSeedData",
            SEED_COLLECTION,
            APP + "seed.internal.MicroSeedData$MicroSample",
            SEED_RECORD);

    /**
     * Records implementing {@code AuditedRecord} whose id and department are written under other property names than
     * {@code id} and {@code department}, by record name, each with its reason. Empty today: stage 5's staged row adds
     * its entry (its entity id is its batch's).
     */
    static final Map<String, AuditFacts> AUDIT_FACT_COMPONENTS = Map.of();

    /** Where an {@code AuditedRecord}'s two facts are written, with the reason it is not {@code id}/{@code department}. */
    record AuditFacts(String idProperty, String departmentProperty, String reason) {}

    // ==== Rule 3's hook (M4.6; the rule is M4.7's) ====

    /**
     * The handlers that will answer M3.8's identified view, each with the action it must audit
     * ({@code IDENTIFIED_RECORD_VIEWED}, added with the first identified screen). Empty until M4.7 builds rule 3 on it,
     * after M3: no such handler exists today, and {@code rule3HookIsEmptyUntilM47} fails as soon as one is listed here
     * without the rule.
     */
    static final Map<String, String> IDENTIFIED_VIEW_ANSWERS = Map.of();

    // ==== Rule 4: an Audited is held by no one but its handler (M4.6) ====

    private static final String AUDITED = APP + "identity.Audited";
    private static final String READ_AUDITED = APP + "identity.ReadAudited";
    private static final String AUDITED_OPEN_API = APP + "identity.internal.AuditedOpenApi";

    /** ReadAudit's entry points: the only methods outside the controllers that may return an Audited. */
    static final Set<String> READ_AUDIT_ENTRY_POINTS = Set.of("detail", "list", "denied");

    /**
     * The reflective calls main code may not make without review (section 5d, (c), rule 4), by owner type and method
     * name; a call on a subtype of the owner counts. {@code Class.newInstance} is added to the plan's list: it builds an
     * object reflectively as {@code Constructor.newInstance} does.
     */
    static final Map<String, Set<String>> BANNED_REFLECTION = Map.of(
            "java.lang.reflect.AccessibleObject", Set.of("setAccessible", "trySetAccessible"),
            "java.lang.Class", Set.of("getDeclaredConstructor", "getDeclaredConstructors", "newInstance"),
            "java.lang.reflect.Constructor", Set.of("newInstance"),
            "org.springframework.util.ReflectionUtils", Set.of("makeAccessible", "accessibleConstructor"),
            "org.springframework.beans.BeanUtils", Set.of("instantiateClass"),
            "java.lang.invoke.MethodHandles", Set.of("privateLookupIn"),
            "java.lang.invoke.MethodHandles$Lookup", Set.of("findConstructor"));

    /**
     * The reviewed reflective calls of main code, by {@code class#method -> Owner.name(parameters)}, each found exactly
     * once, with its reason.
     */
    static final Map<String, String> REFLECTION_ALLOW_LIST = Map.of(
            APP + "identity.internal.DepartmentWriteGuard#computeValue -> ReflectionUtils.makeAccessible(Field)",
            "opens the field named departmentId, of type UUID, of an entity with the department filter, found with"
                    + " ReflectionUtils.findField: a field, never a constructor, and never of Audited, which has no"
                    + " such field",
            // Found by the rule in M4.6's first task (the plan's search named only the call above): newer than it.
            APP + "shared.internal.RefusedSettingFailureAnalyzer#declares -> AccessibleObject.setAccessible(boolean)",
            "opens the static final String fields of the settings record that refused to start, and of its nested"
                    + " classes, to compare the failure's message with the record's own fixed texts: it reads"
                    + " constants, never constructs an object and never reaches an Audited instance");

    // ==== The context mapper (checked in ReadAuditMapperModulesIT) ====

    /** The context mapper's registered modules, by class name, with the reason each carries no serializer of ours. */
    static final Map<String, String> REGISTERED_JACKSON_MODULES = Map.of(
            "org.springframework.boot.jackson.JacksonComponentModule",
            "Boot's module for @JacksonComponent beans: main code has none (output path rule (b) refuses the"
                    + " annotation), so it registers nothing",
            "org.springframework.boot.jackson.JacksonMixinModule",
            "Boot's module for @JacksonMixin classes: main code has none (rule (b) refuses the annotation and every"
                    + " addMixIn call)",
            "org.springframework.data.geo.GeoJacksonModule",
            "Spring Data's serializers for its geo types (Point, Distance, …), which no answer declares",
            "org.springframework.data.web.config.SpringDataJackson3Configuration$PageModule",
            "Spring Data's serializer for its Page type, which no answer declares (rule 2 refuses a non-record"
                    + " class; the pages are records)",
            "org.springframework.modulith.moments.autoconfigure.MomentsJacksonAutoConfiguration$MomentsJacksonModule",
            "Spring Modulith's serializers for its Moments events (passage of time), which no answer declares");

    /** The reviewed lists as one value, so that a planted case can run a rule with its own. */
    record Lists(
            Map<String, String> reviewedAnswerTypes,
            Map<String, String> streamed,
            Map<String, String> exempt,
            Map<String, String> outputPaths,
            Map<String, Integer> wiringCalls,
            Map<String, String> problemMakers,
            Map<String, Integer> propertyCalls) {}

    static final Lists TODAY = new Lists(
            REVIEWED_ANSWER_TYPES,
            STREAMED_ANSWERS_ALLOW_LIST,
            READ_AUDIT_EXEMPT_ALLOW_LIST,
            OUTPUT_PATHS_REVIEWED,
            WIRING_CALLS,
            PROBLEM_MAKERS,
            PROBLEM_PROPERTY_CALLS);

    // =================================================================================================================
    // Today's code
    // =================================================================================================================

    @Test
    void everyNamedTypeLoads() {
        List<String> names = new ArrayList<>();
        names.addAll(WRITER_TYPES);
        names.addAll(WRITER_ANNOTATIONS);
        names.addAll(HANDLER_FUNCTION_TYPES);
        names.addAll(ENDPOINT_ANNOTATIONS);
        names.addAll(PROBLEM_TYPES);
        names.addAll(OUTPUT_PATHS_REVIEWED.keySet());
        names.addAll(PROBLEM_MAKERS.keySet());
        for (String name : names) {
            assertThat(load(name)).as(name).isPresent();
        }
    }

    @Test
    void todaysHandlersMeetRule2() {
        assertThat(rule2(PRODUCTION, TODAY)).isEmpty();
    }

    @Test
    void rule2ReadsTheHandlersSpringSelects() {
        Set<String> read = new TreeSet<>();
        for (JavaClass type : PRODUCTION) {
            if (webClass(type)) {
                read.add(type.getName());
            }
        }
        assertThat(read).isEqualTo(WebArchitectureTest.springWebClasses(MainOutput.classNames()));
        assertThat(read).contains(APP + "shared.internal.ApiExceptionHandler", EXPORT_CONTROLLER);
        Map<String, Integer> handlers = handlerCounts(PRODUCTION);
        assertThat(handlers)
                .as("the advice's handlers are walked (inherited from Spring's ResponseEntityExceptionHandler)")
                .containsKey(APP + "shared.internal.ApiExceptionHandler");
        assertThat(handlers.values().stream().mapToInt(Integer::intValue).sum())
                .as("handlers walked")
                .isGreaterThan(40);
    }

    @Test
    void todaysOutputPathsAreTheReviewedOnes() {
        assertThat(outputPathFindings(PRODUCTION, TODAY)).isEmpty();
    }

    /** The control for rule (a): today's four writing call sites are found. */
    @Test
    void theWritingCallsOfTodayAreFound() {
        assertThat(writingCalls(PRODUCTION))
                .containsExactlyInAnyOrder(
                        ACCESS_CONTEXT_FILTER + " getWriter",
                        DENIED_HANDLER + " getWriter",
                        ENTRY_POINT + " getWriter",
                        EXPORT_RESULTS + " getOutputStream");
    }

    @Test
    void todaysWiringIsTheReviewedOne() {
        assertThat(wiringCounts(PRODUCTION)).isEqualTo(WIRING_CALLS);
        assertThat(rule6Findings(PRODUCTION, TODAY)).isEmpty();
    }

    @Test
    void todaysProblemsComeFromTheReviewedMakers() {
        assertThat(rule5Findings(PRODUCTION, TODAY)).isEmpty();
        assertThat(propertyCallCounts(PRODUCTION)).isEqualTo(PROBLEM_PROPERTY_CALLS);
        assertThat(problemBuilders(PRODUCTION)).containsExactlyInAnyOrderElementsOf(PROBLEM_MAKERS.keySet());
    }

    // =================================================================================================================
    // Planted
    // =================================================================================================================

    /** Each planted answer with the finding that must name it: red for its own reason, not for a side issue. */
    static Stream<Arguments> plantedAnswers() {
        String identified = "answers the identified record";
        return Stream.of(
                Arguments.of(ReadAuditFixtures.UnwrappedIdentified.class, identified),
                Arguments.of(ReadAuditFixtures.ListOfIdentified.class, identified),
                Arguments.of(
                        ReadAuditFixtures.DeclaredObject.class, "java.lang.Object : a class read through its getters"),
                Arguments.of(ReadAuditFixtures.MapKeyedByRecord.class, "a map whose key is not a scalar"),
                Arguments.of(ReadAuditFixtures.JsonValueEnumAnswer.class, "carries @JsonValue"),
                Arguments.of(ReadAuditFixtures.SelfWritingAnswer.class, "writes itself (JacksonSerializable)"),
                Arguments.of(ReadAuditFixtures.GetterAnswer.class, "getter-like method getAccession"),
                Arguments.of(ReadAuditFixtures.NestedAudited.class, "an Audited inside another answer"),
                Arguments.of(ReadAuditFixtures.UnlistedBytes.class, "not on STREAMED_ANSWERS_ALLOW_LIST"),
                Arguments.of(
                        ReadAuditFixtures.DetailOfAPair.class, "a detail answer reaches a second identified record"),
                Arguments.of(
                        ReadAuditFixtures.ListWithASecondIdentified.class,
                        "a list answer reaches an identified record outside its items"),
                Arguments.of(ReadAuditFixtures.ObjectShapedEnumAnswer.class, "carries @JsonFormat"),
                Arguments.of(ReadAuditFixtures.GenericAnswer.class, "a type variable"),
                Arguments.of(ReadAuditFixtures.PolymorphicComponent.class, "carries @JsonTypeInfo"),
                Arguments.of(ReadAuditFixtures.AuditedWithoutAnEntryPoint.class, "reaches neither"),
                Arguments.of(ReadAuditFixtures.UnannotatedSubclass.class, "#added() : answers the identified record"),
                Arguments.of(
                        ReadAuditFixtures.InheritsFromABaseClass.class, "#inherited() : answers the identified record"),
                Arguments.of(
                        ReadAuditFixtures.InheritsAnInterfaceDefault.class,
                        "#inherited() : answers the identified record"),
                Arguments.of(ReadAuditFixtures.ResponseBodyController.class, identified),
                Arguments.of(ReadAuditFixtures.WritesToAnOutputStream.class, "not on STREAMED_ANSWERS_ALLOW_LIST"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("plantedAnswers")
    void aPlantedAnswerIsRefusedByRule2(Class<?> fixture, String expected) {
        assertThat(rule2For(fixture, TODAY))
                .as(fixture.getSimpleName())
                .anyMatch(finding -> finding.contains(expected));
    }

    /**
     * The handlers Spring registers beyond a controller's mapped methods and an advice's exception handlers (privacy
     * review, round 1, finding 1), a text body (finding 3) and an unannotated identifier field in an answer (code review,
     * round 1, finding 1), each refused for its own reason.
     */
    static Stream<Arguments> plantedHandlers() {
        String identified = " : answers the identified record";
        return Stream.of(
                Arguments.of(
                        HandlerFixtures.LocalExceptionHandlerUnwrapped.class,
                        "#existing(java.lang.IllegalStateException)" + identified),
                Arguments.of(HandlerFixtures.StaticHandlers.class, "#read()" + identified),
                Arguments.of(
                        HandlerFixtures.StaticHandlers.class,
                        "#existing(java.lang.IllegalStateException)" + identified),
                Arguments.of(
                        HandlerFixtures.InheritsAnExceptionHandler.class,
                        "#inheritedExisting(java.lang.IllegalStateException)" + identified),
                Arguments.of(HandlerFixtures.ExchangeMapped.class, "#read()" + identified),
                Arguments.of(HandlerFixtures.TextAnswer.class, "#read() : answers bare text"),
                Arguments.of(HandlerFixtures.TextEntityAnswer.class, "#read() : answers bare text"),
                // Round 2: root collections and arrays of text (privacy note 3).
                Arguments.of(HandlerFixtures.TextArrayAnswer.class, "#read() : answers bare text"),
                Arguments.of(HandlerFixtures.TextListAnswer.class, "#read() : answers bare text"),
                Arguments.of(HandlerFixtures.TextSetAnswer.class, "#read() : answers bare text"),
                // Round 2: async answers stay refused (privacy note 7).
                Arguments.of(HandlerFixtures.FutureOfAnAudited.class, "a generic type other than the JDK collections"),
                Arguments.of(HandlerFixtures.DeferredIdentified.class, "a generic type other than the JDK collections"),
                // Round 2: renamed components reach rule 2's own net (code review, suggestion 2; C1).
                Arguments.of(
                        HandlerFixtures.AnswersWrittenByItsAccessor.class,
                        "WrittenByItsAccessor.ref : a component the naming net catches"),
                Arguments.of(
                        HandlerFixtures.AnswersWrittenAsPatientCode.class,
                        "WrittenAsPatientCode.code : a component the naming net catches"),
                Arguments.of(
                        HandlerFixtures.AnswersWrittenByItsConstructor.class,
                        "WrittenByItsConstructor.ref : a component the naming net catches"),
                // Round 2 batch confirm, suggestion 1: only the canonical constructor's parameters are components.
                Arguments.of(
                        HandlerFixtures.AnswersRenamedByAnotherConstructor.class,
                        "RenamedByAnotherConstructor carries @JsonProperty"),
                Arguments.of(
                        HandlerFixtures.AnswersAnUnannotatedIdentifierField.class,
                        "PlantedRow.accessionNo : a component the naming net catches, without @PatientIdentifier"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("plantedHandlers")
    void aPlantedHandlerIsRefusedByRule2(Class<?> fixture, String expected) {
        assertThat(rule2For(fixture, TODAY))
                .as(fixture.getSimpleName())
                .anyMatch(finding -> finding.contains(expected));
    }

    /** Accepted: a controller-local {@code @ExceptionHandler} that answers an {@code Audited} from {@code detail}. */
    @Test
    void aLocalExceptionHandlerAnsweringAnAuditedPassesRule2() {
        assertThat(rule2For(HandlerFixtures.LocalExceptionHandlerAudited.class, TODAY))
                .isEmpty();
        assertThat(handlers(FIXTURES.get(HandlerFixtures.LocalExceptionHandlerAudited.class)))
                .extracting(JavaMethod::getName)
                .as("the exception handler is a handler")
                .contains("existing");
    }

    /** An entry admits exactly one method: an overload with the same name is not reviewed by it. */
    @Test
    void anOverloadIsNotCoveredByItsNamesakesEntry() {
        String owner = HandlerFixtures.OverloadedExempt.class.getName();
        Lists reviewedFirst = new Lists(
                Map.of(),
                Map.of(),
                Map.of(owner + "#create(java.lang.String)", "planted"),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of());

        List<String> findings = rule2For(HandlerFixtures.OverloadedExempt.class, reviewedFirst);

        assertThat(findings)
                .contains(owner + "#create(java.lang.String,java.lang.String) : @ReadAuditExempt without the same"
                        + " reason on"
                        + " READ_AUDIT_EXEMPT_ALLOW_LIST")
                .anyMatch(finding -> finding.startsWith(
                        owner + "#create(java.lang.String,java.lang.String) : answers the identified"))
                .noneMatch(finding -> finding.startsWith(owner + "#create(java.lang.String) :"));
    }

    /** Keys hold full parameter type names: an overload differing only by package is another key (round 2). */
    @Test
    void anOverloadDifferingOnlyByPackageIsNotCovered() {
        String owner = HandlerFixtures.OverloadedByPackage.class.getName();
        Lists reviewedFirst = new Lists(
                Map.of(),
                Map.of(),
                Map.of(owner + "#create(java.util.Date)", "planted"),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of());

        assertThat(rule2For(HandlerFixtures.OverloadedByPackage.class, reviewedFirst))
                .contains(owner + "#create(java.sql.Date) : @ReadAuditExempt without the same reason on"
                        + " READ_AUDIT_EXEMPT_ALLOW_LIST")
                .noneMatch(finding -> finding.startsWith(owner + "#create(java.util.Date) :"));
    }

    /** Today's text answers, as the rule reads them: none in main code; the two planted ones in the fixture tree. */
    @Test
    void theTextAnswersAreComputed() {
        assertThat(textAnswers(PRODUCTION))
                .as("handlers of main code answering bare text")
                .isEmpty();
        assertThat(textAnswers(FIXTURES))
                .containsExactlyInAnyOrder(
                        HandlerFixtures.TextAnswer.class.getName() + "#read()",
                        HandlerFixtures.TextEntityAnswer.class.getName() + "#read()",
                        HandlerFixtures.TextArrayAnswer.class.getName() + "#read()",
                        HandlerFixtures.TextListAnswer.class.getName() + "#read()",
                        HandlerFixtures.TextSetAnswer.class.getName() + "#read()");
    }

    static Set<String> textAnswers(JavaClasses classes) {
        Set<String> text = new TreeSet<>();
        for (JavaClass type : classes) {
            handlerFindings(type, TODAY, new HashSet<>(), new HashSet<>(), text);
        }
        return text;
    }

    /** Every handler-bearing class of the fixture tree is one Spring would treat as a controller or advice, and back. */
    @Test
    void rule2SelectsWhatSpringSelectsInTheFixtures() {
        Set<String> read = new TreeSet<>();
        List<String> names = new ArrayList<>();
        for (JavaClass type : FIXTURES) {
            names.add(type.getName());
            if (webClass(type)) {
                read.add(type.getName());
            }
        }
        assertThat(read)
                .contains(
                        ReadAuditFixtures.UnannotatedSubclass.class.getName(),
                        ReadAuditFixtures.InheritsFromABaseClass.class.getName(),
                        ReadAuditFixtures.ResponseBodyController.class.getName())
                .isEqualTo(WebArchitectureTest.springWebClasses(names));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            classes = {
                ReadAuditFixtures.DetailThroughAHelper.class,
                ReadAuditFixtures.DetailInALambda.class,
                ReadAuditFixtures.ListOfTheAcceptedShape.class
            })
    void anAcceptedAnswerPassesRule2(Class<?> fixture) {
        assertThat(rule2For(fixture, TODAY)).as(fixture.getSimpleName()).isEmpty();
    }

    /** The control: a fixture class Spring would map is one the rule reads (the base class's subclass included). */
    @Test
    void theUnannotatedSubclassAndTheInheritedHandlersAreRead() {
        assertThat(rule2For(ReadAuditFixtures.UnannotatedSubclass.class, TODAY))
                .anyMatch(finding -> finding.contains("#added"));
        assertThat(rule2For(ReadAuditFixtures.InheritsAnInterfaceDefault.class, TODAY))
                .anyMatch(finding -> finding.contains("#inherited"));
        assertThat(WebArchitectureTest.springWebClasses(List.of(ReadAuditFixtures.UnannotatedSubclass.class.getName())))
                .containsExactly(ReadAuditFixtures.UnannotatedSubclass.class.getName());
    }

    /** Each planted output path with the finding that must name it. */
    static Stream<Arguments> plantedOutputPaths() {
        String implementsA = "implements ";
        return Stream.of(
                Arguments.of(
                        ReadAuditFixtures.RouterBeans.class,
                        "returns a org.springframework.web.servlet.function.RouterFunction"),
                Arguments.of(
                        ReadAuditFixtures.PlantedEndpoint.class, "an actuator endpoint answers outside the handlers"),
                Arguments.of(ReadAuditFixtures.PlantedBodyAdvice.class, implementsA + WRITER_TYPES.get(0)),
                Arguments.of(ReadAuditFixtures.PlantedReturnValueHandler.class, implementsA + WRITER_TYPES.get(1)),
                Arguments.of(
                        ReadAuditFixtures.ConverterBeans.class, "returns a " + WRITER_TYPES.get(2) + " from converter"),
                Arguments.of(ReadAuditFixtures.PlantedMvcConfigurer.class, implementsA + WRITER_TYPES.get(3)),
                Arguments.of(ReadAuditFixtures.MixInCustomizer.class, "calls addMixIn (refused outright)"),
                Arguments.of(
                        ReadAuditFixtures.ModuleBeans.class,
                        "returns a tools.jackson.databind.JacksonModule from module"),
                Arguments.of(ReadAuditFixtures.PlantedFilter.class, implementsA + "jakarta.servlet.Filter"),
                Arguments.of(ReadAuditFixtures.WritesTheResponse.class, "writes the response itself (getWriter)"),
                Arguments.of(ReadAuditFixtures.LambdaWriterBeans.class, "writes the response itself (getOutputStream)"),
                Arguments.of(
                        ReadAuditFixtures.LambdaEntryPointConfiguration.class,
                        "wires an answer writer into a chain (1 calls)"),
                Arguments.of(
                        ReadAuditFixtures.LambdaFilterBeans.class,
                        "returns a jakarta.servlet.Filter from lambdaFilter"),
                Arguments.of(ReadAuditFixtures.PlantedInterceptor.class, implementsA + WRITER_TYPES.get(4)),
                Arguments.of(ReadAuditFixtures.PlantedExceptionResolver.class, implementsA + WRITER_TYPES.get(5)),
                Arguments.of(
                        ReadAuditFixtures.PostProcessorConfiguration.class,
                        "wires an answer writer into a chain (1 calls)"),
                Arguments.of(
                        ReadAuditFixtures.LoggingFilterBeans.class,
                        "returns a jakarta.servlet.Filter from requestLogging"),
                // Round 2: views render the model into the body (privacy note 8).
                Arguments.of(HandlerFixtures.PlantedView.class, implementsA + "org.springframework.web.servlet.View"),
                Arguments.of(
                        HandlerFixtures.PlantedViewResolver.class,
                        implementsA + "org.springframework.web.servlet.ViewResolver"),
                Arguments.of(
                        HandlerFixtures.PlantedErrorViewResolver.class,
                        implementsA + "org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("plantedOutputPaths")
    void aPlantedOutputPathIsRefused(Class<?> fixture, String expected) {
        List<String> findings = new ArrayList<>();
        findings.addAll(outputPathFindings(FIXTURES, TODAY));
        findings.addAll(rule6Findings(FIXTURES, TODAY));
        findings.addAll(rule2(FIXTURES, TODAY));
        assertThat(findings.stream().filter(finding -> finding.startsWith(fixture.getName() + " ")))
                .as(fixture.getSimpleName())
                .anyMatch(finding -> finding.contains(expected));
    }

    @Test
    void oneMoreWiringCallInACopyOfTheSecurityConfigurationIsRefused() {
        String copy = ReadAuditFixtures.SecurityConfigurationCopy.class.getName();
        Lists asIfReviewed =
                new Lists(Map.of(), Map.of(), Map.of(), Map.of(copy, "a copy"), Map.of(copy, 6), Map.of(), Map.of());

        assertThat(wiringCounts(FIXTURES)).containsEntry(copy, 7);
        assertThat(rule6Findings(FIXTURES, asIfReviewed).stream().filter(finding -> finding.startsWith(copy + " ")))
                .containsExactly(copy + " makes 7 wiring calls, reviewed for 6");
    }

    @Test
    void aPlantedProblemIsRefusedByRule5() {
        List<String> findings = rule5Findings(FIXTURES, TODAY);

        assertThat(findings)
                .anyMatch(finding -> finding.startsWith(ReadAuditFixtures.BuildsAProblem.class.getName() + " "));
        assertThat(findings)
                .anyMatch(
                        finding -> finding.startsWith(ReadAuditFixtures.PlantedProblemException.class.getName() + " "));
    }

    @Test
    void aSecondPropertyCallInACopyOfExportProblemsIsRefused() {
        String copy = ReadAuditFixtures.ExportProblemsCopy.class.getName();
        Lists asIfReviewed =
                new Lists(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(copy, "a copy"), Map.of(copy, 1));

        assertThat(rule5Findings(FIXTURES, asIfReviewed).stream().filter(finding -> finding.startsWith(copy + " ")))
                .containsExactly(copy + " makes 2 ProblemDetail property calls, reviewed for 1");
    }

    // =================================================================================================================
    // Rule 2
    // =================================================================================================================

    /** Every rule 2 finding of {@code classes}, and every reviewed entry of {@code lists} that no handler used. */
    static List<String> rule2(JavaClasses classes, Lists lists) {
        List<String> findings = new ArrayList<>();
        Set<String> used = new HashSet<>();
        Set<String> streamedSeen = new HashSet<>();
        Set<String> textSeen = new HashSet<>();
        for (JavaClass type : classes) {
            findings.addAll(handlerFindings(type, lists, used, streamedSeen, textSeen));
            findings.addAll(answersOutsideHandlers(type));
        }
        for (String entry : new TreeSet<>(lists.reviewedAnswerTypes().keySet())) {
            if (!used.contains(entry)) {
                findings.add(entry + " : on REVIEWED_ANSWER_TYPES but met by no handler (stale)");
            }
        }
        for (String handler : new TreeSet<>(TEXT_ANSWERS_ALLOW_LIST.keySet())) {
            if (classes.contain(handler.substring(0, handler.indexOf('#'))) && !textSeen.contains(handler)) {
                findings.add(handler + " : on TEXT_ANSWERS_ALLOW_LIST but no such text answer (stale)");
            }
        }
        for (String handler : new TreeSet<>(lists.streamed().keySet())) {
            if (!streamedSeen.contains(handler)) {
                findings.add(handler + " : on STREAMED_ANSWERS_ALLOW_LIST but no such streamed handler (stale)");
            }
        }
        return findings;
    }

    /** The rule 2 findings of one planted class (no staleness: the lists are today's). */
    static List<String> rule2For(Class<?> fixture, Lists lists) {
        assertThat(FIXTURES.contain(fixture.getName())).as(fixture.getName()).isTrue();
        JavaClass type = FIXTURES.get(fixture);
        List<String> findings = new ArrayList<>(handlerFindings(type, lists, new HashSet<>(), new HashSet<>()));
        findings.addAll(answersOutsideHandlers(type));
        return findings;
    }

    static Map<String, Integer> handlerCounts(JavaClasses classes) {
        Map<String, Integer> counts = new TreeMap<>();
        for (JavaClass type : classes) {
            int handlers = handlers(type).size();
            if (handlers > 0) {
                counts.put(type.getName(), handlers);
            }
        }
        return counts;
    }

    /**
     * Whether rule 2 reads the class: a controller or an advice by {@code WebArchitectureTest}'s definition (the
     * annotation on the class, a superclass or an interface, directly or as a meta-annotation).
     */
    static boolean webClass(JavaClass type) {
        return WebArchitectureTest.isController(type) || WebArchitectureTest.isAdvice(type);
    }

    /**
     * The annotations that make a declaration of a web class a handler, as Spring registers them: a mapping
     * ({@code @RequestMapping} and its shortcuts, and {@code @HttpExchange}, which Spring 7's
     * {@code RequestMappingHandlerMapping} maps too) and {@code @ExceptionHandler}, whose return value the same
     * converters write whether it is declared on an advice or on the controller itself.
     */
    static final List<String> HANDLER_ANNOTATIONS = List.of(
            "org.springframework.web.bind.annotation.RequestMapping",
            "org.springframework.web.service.annotation.HttpExchange",
            ExceptionHandler.class.getName());

    /**
     * The handler declarations of a web class (the unit's privacy review, round 1, finding 1): every declaration of its
     * whole hierarchy (the class, its superclasses and its interfaces; inherited, default and static methods included)
     * that carries one of {@link #HANDLER_ANNOTATIONS} directly or as a meta-annotation, on itself or on a declaration it
     * overrides ({@code WebArchitectureTest.family}). Computed by type, for controllers and advice alike: a mapping on
     * an advice, which Spring does not register, is walked as well (a superset). Bridge and other synthetic methods are
     * skipped, as Spring skips them; the declaration they bridge to is walked. No ban of {@code WebArchitectureTest} is
     * relied on: {@code @HttpExchange} is banned there and read here all the same.
     */
    static List<JavaMethod> handlers(JavaClass type) {
        List<JavaMethod> handlers = new ArrayList<>();
        if (!webClass(type)) {
            return handlers;
        }
        for (JavaMethod method : WebArchitectureTest.declarations(type)) {
            if (method.getModifiers().contains(JavaModifier.BRIDGE)
                    || method.getModifiers().contains(JavaModifier.SYNTHETIC)) {
                continue;
            }
            boolean handler = WebArchitectureTest.family(type, method).stream()
                    .anyMatch(member -> HANDLER_ANNOTATIONS.stream()
                            .anyMatch(annotation ->
                                    member.isAnnotatedWith(annotation) || member.isMetaAnnotatedWith(annotation)));
            if (handler) {
                handlers.add(method);
            }
        }
        handlers.sort((a, b) -> a.getFullName().compareTo(b.getFullName()));
        return handlers;
    }

    /**
     * A handler's key on the reviewed lists: the web class, the method's name and its erased parameter types by full
     * name, e.g. {@code ...SampleController#createSample(java.lang.String,java.io.InputStream)} (privacy review round 1,
     * finding 2, and round 2, note 9; code review round 1, suggestion 8: an overload is another key, also when its
     * parameters differ only by package, so an entry admits exactly one method).
     */
    static String site(JavaClass type, JavaMethod method) {
        return type.getName() + "#" + method.getName() + "("
                + String.join(
                        ",",
                        method.getRawParameterTypes().stream()
                                .map(JavaClass::getName)
                                .toList())
                + ")";
    }

    private static List<String> handlerFindings(
            JavaClass type, Lists lists, Set<String> usedReviewed, Set<String> streamedSeen) {
        return handlerFindings(type, lists, usedReviewed, streamedSeen, new HashSet<>());
    }

    private static List<String> handlerFindings(
            JavaClass type, Lists lists, Set<String> usedReviewed, Set<String> streamedSeen, Set<String> textSeen) {
        List<String> findings = new ArrayList<>();
        for (JavaMethod handler : handlers(type)) {
            String site = site(type, handler);
            Method reflected;
            try {
                reflected = handler.reflect();
            } catch (RuntimeException | LinkageError unloadable) {
                findings.add(site + " : the handler cannot be loaded, so its answer cannot be read");
                continue;
            }
            Walk walk = new Walk(site, lists.reviewedAnswerTypes(), usedReviewed);
            boolean writesItself = Arrays.stream(reflected.getParameterTypes())
                    .anyMatch(parameter -> jakarta.servlet.ServletResponse.class.isAssignableFrom(parameter)
                            || OutputStream.class.isAssignableFrom(parameter)
                            || Writer.class.isAssignableFrom(parameter));
            if (writesItself) {
                walk.streamed = true;
            }
            walk.root(reflected.getGenericReturnType());
            if (walk.text) {
                textSeen.add(site);
                if (!TEXT_ANSWERS_ALLOW_LIST.containsKey(site)) {
                    findings.add(site + " : answers bare text (a String or CharSequence body), whose content no rule"
                            + " reads, and is not on TEXT_ANSWERS_ALLOW_LIST");
                }
            }
            if (walk.streamed) {
                streamedSeen.add(site);
                if (!lists.streamed().containsKey(site)) {
                    findings.add(site + " : a streamed answer (it writes the response itself, or answers bytes or a"
                            + " resource) that is not on STREAMED_ANSWERS_ALLOW_LIST");
                }
            }
            findings.addAll(walk.findings);
            ReadAuditExempt exempt = reflected.getAnnotation(ReadAuditExempt.class);
            String listedReason = lists.exempt().get(site);
            if (exempt != null && !exempt.value().equals(listedReason)) {
                findings.add(site + " : @ReadAuditExempt without the same reason on READ_AUDIT_EXEMPT_ALLOW_LIST");
            }
            if (!walk.identifiedOutside.isEmpty()
                    && (exempt == null || !exempt.value().equals(listedReason))) {
                for (String where : walk.identifiedOutside) {
                    findings.add(site + " : answers the identified record " + where
                            + " outside an Audited (and is not an exempt handler)");
                }
            }
            if (walk.auditedBody != null) {
                findings.addAll(auditedShape(site, type, handler, walk));
            }
        }
        return findings;
    }

    /** Main code may not answer outside handler methods: router functions and actuator endpoints are refused. */
    private static List<String> answersOutsideHandlers(JavaClass type) {
        List<String> findings = new ArrayList<>();
        for (String annotation : ENDPOINT_ANNOTATIONS) {
            if (type.isAnnotatedWith(annotation) || type.isMetaAnnotatedWith(annotation)) {
                findings.add(type.getName() + " : an actuator endpoint answers outside the handlers");
            }
        }
        for (JavaMethod method : type.getMethods()) {
            for (String function : HANDLER_FUNCTION_TYPES) {
                if (assignable(method.getRawReturnType().getName(), function)) {
                    findings.add(type.getName() + " : " + method.getName() + " returns a " + function);
                }
            }
        }
        if (!type.isInterface()
                && HANDLER_FUNCTION_TYPES.stream().anyMatch(function -> assignable(type.getName(), function))) {
            findings.add(type.getName() + " : implements a router or handler function");
        }
        return findings;
    }

    /** Where the walk is: the handler's body, the body of a top-level ResponseEntity, or inside it. */
    private enum Position {
        ROOT,
        ENTITY_BODY,
        NESTED
    }

    /** One handler's walk of its declared answer. */
    private static final class Walk {

        final String site;
        final Map<String, String> reviewed;
        final Set<String> used;
        final List<String> findings = new ArrayList<>();
        /** Identified records reached outside any Audited, by where. */
        final List<String> identifiedOutside = new ArrayList<>();
        /** Identified records reached inside the Audited, with their path. */
        final List<String> identifiedInside = new ArrayList<>();

        boolean streamed;
        /** The body itself (or a top-level ResponseEntity's body) is a String or another CharSequence. */
        boolean text;

        Type auditedBody;
        boolean inAudited;
        final Deque<Type> visiting = new ArrayDeque<>();

        Walk(String site, Map<String, String> reviewed, Set<String> used) {
            this.site = site;
            this.reviewed = reviewed;
            this.used = used;
        }

        void root(Type type) {
            walk(type, site, Position.ROOT);
        }

        void walk(Type type, String where, Position position) {
            if (type instanceof Class<?> raw) {
                walkClass(raw, where, position);
            } else if (type instanceof ParameterizedType parameterized) {
                walkParameterized(parameterized, where, position);
            } else if (type instanceof GenericArrayType array) {
                walk(array.getGenericComponentType(), where + "[]", Position.NESTED);
            } else if (type instanceof TypeVariable<?> variable) {
                finding(where, "a type variable " + variable.getName() + ", which the walk cannot resolve");
            } else if (type instanceof WildcardType) {
                finding(where, "a wildcard, which the walk cannot resolve");
            } else {
                finding(where, "a type the walk does not know: " + type);
            }
        }

        private void walkClass(Class<?> raw, String where, Position position) {
            if (position != Position.NESTED && !inAudited && CharSequence.class.isAssignableFrom(raw)) {
                text = true;
                return;
            }
            if (raw == void.class || raw == Void.class || SCALARS.containsKey(raw)) {
                return;
            }
            if (raw == byte[].class
                    || assignable(raw.getName(), "org.springframework.core.io.Resource")
                    || assignable(
                            raw.getName(),
                            "org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody")) {
                if (position == Position.NESTED) {
                    finding(where, "bytes or a resource inside an answer: " + raw.getName());
                } else {
                    streamed = true;
                }
                return;
            }
            if (raw.isArray()) {
                if (position != Position.NESTED
                        && !inAudited
                        && CharSequence.class.isAssignableFrom(raw.getComponentType())) {
                    text = true;
                    return;
                }
                walk(raw.getComponentType(), where + "[]", Position.NESTED);
                return;
            }
            if (raw == Audited.class || COLLECTIONS.contains(raw) || MAPS.contains(raw) || raw == Optional.class) {
                finding(where, "a raw generic " + raw.getName() + ", whose content the walk cannot resolve");
                return;
            }
            if (raw.isEnum()) {
                findings.addAll(jacksonFindings(where, raw));
                if (tools.jackson.databind.JacksonSerializable.class.isAssignableFrom(raw)) {
                    finding(where, raw.getName() + " writes itself (JacksonSerializable)");
                }
                return;
            }
            if (raw.isRecord()) {
                walkRecord(raw, where);
                return;
            }
            if (!reviewed.containsKey(where + " : " + raw.getName())) {
                findings.addAll(jacksonFindings(where, raw));
            }
            reviewedOrFinding(
                    where,
                    raw.getName(),
                    raw.isInterface()
                            ? "an interface other than the JDK collections"
                            : "a class read through its getters, not a record");
        }

        private void walkRecord(Class<?> record, String where) {
            if (visiting.contains(record)) {
                return;
            }
            visiting.push(record);
            try {
                findings.addAll(jacksonFindings(where, record));
                findings.addAll(recordShapeFindings(where, record));
                boolean identified = Arrays.stream(record.getRecordComponents())
                        .anyMatch(component -> component.isAnnotationPresent(PatientIdentifier.class));
                if (identified) {
                    (inAudited ? identifiedInside : identifiedOutside).add(record.getName() + " at " + where);
                }
                for (RecordComponent component : record.getRecordComponents()) {
                    String at = record.getName() + "." + component.getName();
                    if (netCatches(component) && !component.isAnnotationPresent(PatientIdentifier.class)) {
                        finding(
                                at,
                                "a component the naming net catches, without @PatientIdentifier, in a declared"
                                        + " answer (a field on NAMING_NET_ALLOW_LIST may never be answered)");
                    }
                    walk(component.getGenericType(), at, Position.NESTED);
                }
            } finally {
                visiting.pop();
            }
        }

        private void walkParameterized(ParameterizedType parameterized, String where, Position position) {
            if (!(parameterized.getRawType() instanceof Class<?> raw)) {
                finding(where, "a generic type the walk cannot resolve: " + parameterized);
                return;
            }
            Type[] arguments = parameterized.getActualTypeArguments();
            if (HttpEntity.class.isAssignableFrom(raw)) {
                if (position != Position.ROOT) {
                    finding(where, "a ResponseEntity or HttpEntity inside an answer");
                    return;
                }
                walk(arguments[0], where, Position.ENTITY_BODY);
                return;
            }
            if (raw == Audited.class) {
                if (position == Position.NESTED || inAudited) {
                    finding(where, "an Audited inside another answer: only the whole body or a ResponseEntity's");
                    return;
                }
                auditedBody = arguments[0];
                inAudited = true;
                try {
                    walk(arguments[0], where, Position.NESTED);
                } finally {
                    inAudited = false;
                }
                return;
            }
            if (raw == Optional.class) {
                walk(arguments[0], where, position);
                return;
            }
            if (COLLECTIONS.contains(raw)) {
                if (position != Position.NESTED
                        && !inAudited
                        && arguments[0] instanceof Class<?> element
                        && CharSequence.class.isAssignableFrom(element)) {
                    text = true;
                    return;
                }
                walk(arguments[0], where + "[]", Position.NESTED);
                return;
            }
            if (MAPS.contains(raw)) {
                Type key = arguments[0];
                boolean scalarKey = key instanceof Class<?> keyClass
                        && (MAP_KEYS.contains(keyClass)
                                || (keyClass.isEnum()
                                        && jacksonFindings(where, keyClass).isEmpty()));
                if (!scalarKey) {
                    finding(where, "a map whose key is not a scalar: " + key.getTypeName());
                }
                walk(arguments[1], where + "{}", Position.NESTED);
                return;
            }
            reviewedOrFinding(where, parameterized.getTypeName(), "a generic type other than the JDK collections");
        }

        private void reviewedOrFinding(String where, String typeName, String what) {
            String key = where + " : " + typeName;
            if (reviewed.containsKey(key)) {
                used.add(key);
                return;
            }
            findings.add(key + " : " + what + ", not on REVIEWED_ANSWER_TYPES");
        }

        private void finding(String where, String what) {
            findings.add(where + " : " + what);
        }
    }

    /** The shape an Audited body must have for the entry point its handler calls. */
    private static List<String> auditedShape(String site, JavaClass type, JavaMethod handler, Walk walk) {
        List<String> findings = new ArrayList<>();
        Set<String> entries = entryPoints(type, handler);
        if (entries.size() != 1) {
            findings.add(site + " : declares an Audited answer but reaches " + (entries.isEmpty() ? "neither" : "both")
                    + " ReadAudit.detail and ReadAudit.list");
            return findings;
        }
        Type body = walk.auditedBody;
        if (!(body instanceof Class<?> root) || !root.isRecord()) {
            findings.add(site + " : the Audited body is not a record: " + body.getTypeName());
            return findings;
        }
        if (entries.contains("detail")) {
            for (String identified : walk.identifiedInside) {
                if (!identified.equals(root.getName() + " at " + site)) {
                    findings.add(site + " : a detail answer reaches a second identified record, " + identified);
                }
            }
            return findings;
        }
        // list: the root is an AuditedPage<E>; identified records only as E, the element of exactly one List<E>.
        Class<?> element = pageElement(root);
        if (element == null) {
            findings.add(site + " : a list answer's body is not an AuditedPage of a record: " + root.getName());
            return findings;
        }
        List<String> itemLists = new ArrayList<>();
        for (RecordComponent component : root.getRecordComponents()) {
            if (component.getGenericType() instanceof ParameterizedType list
                    && list.getRawType() == List.class
                    && list.getActualTypeArguments()[0] == element) {
                itemLists.add(component.getName());
            }
        }
        if (itemLists.size() != 1) {
            findings.add(site + " : a list answer must hold its items in exactly one List<" + element.getSimpleName()
                    + ">, found " + itemLists);
            return findings;
        }
        String items = root.getName() + "." + itemLists.get(0) + "[]";
        for (String identified : walk.identifiedInside) {
            if (!identified.equals(element.getName() + " at " + items)) {
                findings.add(site + " : a list answer reaches an identified record outside its items, " + identified);
            }
        }
        return findings;
    }

    /** {@code E} of a record implementing {@code AuditedPage<E>}, or null. */
    private static Class<?> pageElement(Class<?> root) {
        for (Type implemented : root.getGenericInterfaces()) {
            if (implemented instanceof ParameterizedType page
                    && page.getRawType() == AuditedPage.class
                    && page.getActualTypeArguments()[0] instanceof Class<?> element) {
                return element;
            }
        }
        return null;
    }

    /**
     * Which {@code ReadAudit} entry points a handler reaches: its own calls and method references, those of the
     * private methods of its class it calls (recursively), and those of its lambdas (ArchUnit attributes a lambda's
     * calls to its enclosing method; the synthetic {@code lambda$<name>$n} methods are followed as well).
     */
    static Set<String> entryPoints(JavaClass type, JavaMethod handler) {
        Set<String> entries = new TreeSet<>();
        Deque<JavaCodeUnit> pending = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        pending.push(handler);
        JavaClass owner = handler.getOwner();
        for (JavaMethod method : owner.getMethods()) {
            if (method.getName().startsWith("lambda$" + handler.getName() + "$")) {
                pending.push(method);
            }
        }
        while (!pending.isEmpty()) {
            JavaCodeUnit unit = pending.pop();
            if (!seen.add(unit.getFullName())) {
                continue;
            }
            List<JavaAccess<?>> accesses = new ArrayList<>(unit.getMethodCallsFromSelf());
            accesses.addAll(unit.getMethodReferencesFromSelf());
            for (JavaAccess<?> access : accesses) {
                String targetOwner = access.getTargetOwner().getName();
                if (targetOwner.equals(READ_AUDIT) && Set.of("detail", "list").contains(access.getName())) {
                    entries.add(access.getName());
                } else if (targetOwner.equals(owner.getName())) {
                    owner.getMethods().stream()
                            .filter(candidate -> candidate.getName().equals(access.getName())
                                    && candidate.getModifiers().contains(JavaModifier.PRIVATE))
                            .forEach(pending::push);
                }
            }
        }
        return entries;
    }

    /** The Jackson annotations of a type and its whole hierarchy that are not admitted where they are. */
    static List<String> jacksonFindings(String where, Class<?> type) {
        List<String> findings = new ArrayList<>();
        Set<String> componentNames = new HashSet<>();
        if (type.isRecord()) {
            for (RecordComponent component : type.getRecordComponents()) {
                componentNames.add(component.getName());
            }
        }
        for (Class<?> member : hierarchy(type)) {
            check(findings, where, member, member, Kind.TYPE, componentNames);
            for (Field field : member.getDeclaredFields()) {
                Kind kind = field.isEnumConstant()
                        ? Kind.ENUM_CONSTANT
                        : (componentNames.contains(field.getName()) && member == type ? Kind.COMPONENT : Kind.OTHER);
                check(findings, where, member, field, kind, componentNames);
            }
            for (Method method : member.getDeclaredMethods()) {
                Kind kind =
                        member == type && method.getParameterCount() == 0 && componentNames.contains(method.getName())
                                ? Kind.COMPONENT
                                : Kind.OTHER;
                check(findings, where, member, method, kind, componentNames);
                for (Annotation[] parameter : method.getParameterAnnotations()) {
                    for (Annotation annotation : parameter) {
                        checkOne(findings, where, member, annotation, Kind.OTHER);
                    }
                }
            }
            for (Constructor<?> constructor : member.getDeclaredConstructors()) {
                check(findings, where, member, constructor, Kind.OTHER, componentNames);
                // Only the canonical constructor's parameters are the components (round 2 batch confirm, suggestion
                // 1): a @JsonProperty on another constructor's parameter is refused like any other place.
                Kind parameterKind = member == type && canonical(member, constructor) ? Kind.COMPONENT : Kind.OTHER;
                for (Annotation[] parameter : constructor.getParameterAnnotations()) {
                    for (Annotation annotation : parameter) {
                        checkOne(findings, where, member, annotation, parameterKind);
                    }
                }
            }
            if (member.isRecord()) {
                for (RecordComponent component : member.getRecordComponents()) {
                    for (Annotation annotation : component.getDeclaredAnnotations()) {
                        checkOne(findings, where, member, annotation, Kind.COMPONENT);
                    }
                }
            }
        }
        return findings;
    }

    /** Whether {@code constructor} is the canonical constructor of the record {@code type} (never of a non-record). */
    private static boolean canonical(Class<?> type, Constructor<?> constructor) {
        if (!type.isRecord()) {
            return false;
        }
        Class<?>[] components = Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getType)
                .toArray(Class<?>[]::new);
        return Arrays.equals(constructor.getParameterTypes(), components);
    }

    private enum Kind {
        TYPE,
        COMPONENT,
        ENUM_CONSTANT,
        OTHER
    }

    private static void check(
            List<String> findings,
            String where,
            Class<?> member,
            AnnotatedElement element,
            Kind kind,
            Set<String> componentNames) {
        for (Annotation annotation : element.getDeclaredAnnotations()) {
            checkOne(findings, where, member, annotation, kind);
        }
    }

    private static void checkOne(
            List<String> findings, String where, Class<?> member, Annotation annotation, Kind kind) {
        Class<? extends Annotation> annotationType = annotation.annotationType();
        if (!isJackson(annotationType)) {
            return;
        }
        String name = annotationType.getName();
        boolean admitted = name.equals(JsonInclude.class.getName())
                || (name.equals(JsonProperty.class.getName())
                        && (kind == Kind.ENUM_CONSTANT || kind == Kind.COMPONENT));
        if (!admitted) {
            findings.add(where + " : " + member.getName() + " carries @" + annotationType.getSimpleName()
                    + ", which is not admitted there (ADMITTED_JACKSON_ANNOTATIONS)");
        }
    }

    private static boolean isJackson(Class<? extends Annotation> annotationType) {
        String name = annotationType.getName();
        return name.startsWith("com.fasterxml.jackson.")
                || name.startsWith("tools.jackson.")
                || annotationType.isAnnotationPresent(com.fasterxml.jackson.annotation.JacksonAnnotationsInside.class);
    }

    /** A getter-like method of a record (also inherited or a default) that is not a component accessor. */
    private static List<String> recordShapeFindings(String where, Class<?> record) {
        List<String> findings = new ArrayList<>();
        if (tools.jackson.databind.JacksonSerializable.class.isAssignableFrom(record)) {
            findings.add(where + " : " + record.getName() + " writes itself (JacksonSerializable)");
        }
        Set<String> accessors = new HashSet<>();
        for (RecordComponent component : record.getRecordComponents()) {
            accessors.add(component.getName());
        }
        for (Method method : record.getMethods()) {
            if (method.getDeclaringClass() == Object.class
                    || Modifier.isStatic(method.getModifiers())
                    || method.getParameterCount() != 0
                    || method.getReturnType() == void.class
                    || accessors.contains(method.getName())) {
                continue;
            }
            if (GETTER_LIKE.matcher(method.getName()).matches()) {
                findings.add(where + " : " + record.getName() + " has a getter-like method " + method.getName()
                        + " that is not a component accessor (Jackson would write it)");
            }
        }
        return findings;
    }

    private static final Pattern GETTER_LIKE = Pattern.compile("(get|is)[A-Z].*");

    /** The type, its superclasses and all its interfaces (recursively). */
    private static Set<Class<?>> hierarchy(Class<?> type) {
        Set<Class<?>> all = new LinkedHashSet<>();
        Deque<Class<?>> pending = new ArrayDeque<>();
        pending.push(type);
        while (!pending.isEmpty()) {
            Class<?> next = pending.pop();
            if (next == Object.class || !all.add(next)) {
                continue;
            }
            if (next.getSuperclass() != null) {
                pending.push(next.getSuperclass());
            }
            for (Class<?> implemented : next.getInterfaces()) {
                pending.push(implemented);
            }
        }
        return all;
    }

    // =================================================================================================================
    // Output paths: (a) writing calls, (b) writer types; rule 6: wiring calls
    // =================================================================================================================

    private static final Set<String> WRITING_METHODS =
            Set.of("getWriter", "getOutputStream", "sendError", "sendRedirect");

    /** Every writing call of (a), as "class name" or "class#handler name" when made in a handler method. */
    static List<String> writingCalls(JavaClasses classes) {
        List<String> calls = new ArrayList<>();
        for (JavaClass type : classes) {
            List<JavaAccess<?>> accesses = new ArrayList<>(type.getMethodCallsFromSelf());
            accesses.addAll(type.getMethodReferencesFromSelf());
            for (JavaAccess<?> access : accesses) {
                String owner = access.getTargetOwner().getName();
                boolean writes = (WRITING_METHODS.contains(access.getName())
                                && assignable(owner, "jakarta.servlet.ServletResponse"))
                        || (access.getName().equals("getBody")
                                && assignable(owner, "org.springframework.http.HttpOutputMessage"));
                if (writes) {
                    calls.add(attributed(access.getOriginOwner()) + handlerPart(type, access) + " " + access.getName());
                }
            }
        }
        return calls;
    }

    /** "#method(parameters)" when the call is made in a handler method of a web class, else "". */
    private static String handlerPart(JavaClass type, JavaAccess<?> access) {
        if (access.getOrigin() instanceof JavaMethod origin && handlers(type).contains(origin)) {
            return site(type, origin).substring(type.getName().length());
        }
        return "";
    }

    static List<String> outputPathFindings(JavaClasses classes, Lists lists) {
        List<String> findings = new ArrayList<>();
        for (String call : writingCalls(classes)) {
            String owner = call.substring(0, call.indexOf(' '));
            String handler = owner.contains("#") ? owner : null;
            String type = owner.contains("#") ? owner.substring(0, owner.indexOf('#')) : owner;
            if (!lists.outputPaths().containsKey(type)
                    && (handler == null || !lists.streamed().containsKey(handler))) {
                findings.add(type + " writes the response itself (" + call.substring(call.indexOf(' ') + 1)
                        + "), and is neither on OUTPUT_PATHS_REVIEWED nor a streamed handler");
            }
        }
        for (JavaClass type : classes) {
            String name = attributed(type);
            boolean reviewed = lists.outputPaths().containsKey(name);
            for (String writer : WRITER_TYPES) {
                if (!type.isInterface() && assignable(type.getName(), writer) && !reviewed) {
                    findings.add(name + " implements " + writer + " and is not on OUTPUT_PATHS_REVIEWED");
                }
            }
            for (JavaMethod method : type.getMethods()) {
                for (String writer : WRITER_TYPES) {
                    if (assignable(method.getRawReturnType().getName(), writer) && !reviewed) {
                        findings.add(name + " returns a " + writer + " from " + method.getName()
                                + " and is not on OUTPUT_PATHS_REVIEWED");
                    }
                }
            }
            for (String annotation : WRITER_ANNOTATIONS) {
                if (type.isAnnotatedWith(annotation) || type.isMetaAnnotatedWith(annotation)) {
                    findings.add(name + " is annotated " + annotation);
                }
            }
            for (JavaAccess<?> access : type.getMethodCallsFromSelf()) {
                if (access.getName().equals("addMixIn") || access.getName().equals("addMixIns")) {
                    findings.add(name + " calls " + access.getName() + " (refused outright)");
                }
            }
        }
        return findings;
    }

    /** Rule 6: the wiring calls of each class (a method with a parameter of a writer type, or withObjectPostProcessor). */
    static Map<String, Integer> wiringCounts(JavaClasses classes) {
        Map<String, Integer> counts = new TreeMap<>();
        for (JavaClass type : classes) {
            List<JavaAccess<?>> accesses = new ArrayList<>(type.getMethodCallsFromSelf());
            accesses.addAll(type.getMethodReferencesFromSelf());
            for (JavaAccess<?> access : accesses) {
                if (isWiring(access)) {
                    counts.merge(attributed(access.getOriginOwner()), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    private static boolean isWiring(JavaAccess<?> access) {
        if (access.getName().equals("withObjectPostProcessor")) {
            return true;
        }
        if (!(access.getTarget()
                instanceof com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget target)) {
            return false;
        }
        for (JavaClass parameter : target.getRawParameterTypes()) {
            for (String writer : WRITER_TYPES) {
                if (assignable(parameter.getName(), writer)) {
                    return true;
                }
            }
        }
        return false;
    }

    static List<String> rule6Findings(JavaClasses classes, Lists lists) {
        List<String> findings = new ArrayList<>();
        Map<String, Integer> counts = wiringCounts(classes);
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            String type = entry.getKey();
            if (!lists.outputPaths().containsKey(type)) {
                findings.add(type + " wires an answer writer into a chain (" + entry.getValue()
                        + " calls) and is not on OUTPUT_PATHS_REVIEWED");
            } else if (!entry.getValue().equals(lists.wiringCalls().get(type))) {
                findings.add(type + " makes " + entry.getValue() + " wiring calls, reviewed for "
                        + lists.wiringCalls().get(type));
            }
        }
        for (String type : lists.wiringCalls().keySet()) {
            if (classes.contain(type) && !counts.containsKey(type)) {
                findings.add(type + " makes no wiring call, reviewed for "
                        + lists.wiringCalls().get(type));
            }
        }
        return findings;
    }

    // =================================================================================================================
    // Rule 5
    // =================================================================================================================

    /** The classes that build a problem: a constructor or static factory of a problem type, or a subclass of one. */
    static Set<String> problemBuilders(JavaClasses classes) {
        Set<String> builders = new TreeSet<>();
        for (JavaClass type : classes) {
            if (!type.isInterface()
                    && PROBLEM_TYPES.stream().anyMatch(problem -> assignable(type.getName(), problem))) {
                builders.add(attributed(type));
            }
            List<JavaAccess<?>> constructions = new ArrayList<>(type.getConstructorCallsFromSelf());
            constructions.addAll(type.getConstructorReferencesFromSelf());
            for (JavaAccess<?> access : constructions) {
                if (isProblemType(access.getTargetOwner().getName())) {
                    builders.add(attributed(access.getOriginOwner()));
                }
            }
            List<JavaAccess<?>> calls = new ArrayList<>(type.getMethodCallsFromSelf());
            calls.addAll(type.getMethodReferencesFromSelf());
            for (JavaAccess<?> access : calls) {
                if (isProblemType(access.getTargetOwner().getName()) && isStatic(access)) {
                    builders.add(attributed(access.getOriginOwner()));
                }
            }
        }
        return builders;
    }

    static Map<String, Integer> propertyCallCounts(JavaClasses classes) {
        Map<String, Integer> counts = new TreeMap<>();
        for (JavaClass type : classes) {
            List<JavaAccess<?>> calls = new ArrayList<>(type.getMethodCallsFromSelf());
            calls.addAll(type.getMethodReferencesFromSelf());
            for (JavaAccess<?> access : calls) {
                if ((access.getName().equals("setProperty") || access.getName().equals("setProperties"))
                        && assignable(access.getTargetOwner().getName(), "org.springframework.http.ProblemDetail")) {
                    counts.merge(attributed(access.getOriginOwner()), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    static List<String> rule5Findings(JavaClasses classes, Lists lists) {
        List<String> findings = new ArrayList<>();
        for (String builder : problemBuilders(classes)) {
            if (!lists.problemMakers().containsKey(builder)) {
                findings.add(builder + " builds a problem and is not on PROBLEM_MAKERS");
            }
        }
        Map<String, Integer> counts = propertyCallCounts(classes);
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            Integer reviewed = lists.propertyCalls().get(entry.getKey());
            if (!entry.getValue().equals(reviewed)) {
                findings.add(entry.getKey() + " makes " + entry.getValue()
                        + " ProblemDetail property calls, reviewed for " + reviewed);
            }
        }
        return findings;
    }

    private static boolean isProblemType(String owner) {
        return PROBLEM_TYPES.stream().anyMatch(problem -> assignable(owner, problem));
    }

    /** Whether the target of a call is static; an unresolvable target counts as static (refused, not skipped). */
    private static boolean isStatic(JavaAccess<?> access) {
        if (access.getTarget() instanceof com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget target) {
            return target.resolveMember()
                    .map(member -> member.getModifiers().contains(JavaModifier.STATIC))
                    .orElse(true);
        }
        return true;
    }

    // =================================================================================================================
    // Rule 1 (M4.6)
    // =================================================================================================================

    @Test
    void todaysCodeMeetsRule1() {
        assertThat(rule1Findings(PRODUCTION, NAMING_NET_ALLOW_LIST)).isEmpty();
        assertThat(NAMING_NET_ALLOW_LIST.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    /** The positive control: the three answer components carry the annotation, and the records are what rule 1 reads. */
    @Test
    void rule1ReadsTodaysIdentifiedRecordsAndPages() {
        assertThat(identifiedRecords(PRODUCTION))
                .containsExactlyInAnyOrder(
                        APP + "accessioning.internal.SampleResponse", APP + "results.internal.ResultResponse");
        assertThat(annotatedFields(PRODUCTION))
                .contains(
                        APP + "accessioning.internal.SampleResponse.accessionNo",
                        APP + "accessioning.internal.SampleResponse.patientCode",
                        APP + "results.internal.ResultResponse.accessionNo");
        assertThat(auditedPages(PRODUCTION)).containsExactly(APP + "results.internal.ResultPageResponse");
    }

    static Stream<Arguments> plantedIdentifiedRecords() {
        return Stream.of(
                Arguments.of(IdentifierFixtures.PlantedRow.class, "matches the naming net"),
                Arguments.of(IdentifierFixtures.WrittenAsPatientCode.class, "matches the naming net"),
                Arguments.of(IdentifierFixtures.NotAnAuditedRecord.class, "does not implement AuditedRecord"),
                Arguments.of(IdentifierFixtures.GeneratedToString.class, "toString() prints its identifier"),
                Arguments.of(IdentifierFixtures.CopyingPage.class, "auditedItems() does not return its own list"),
                Arguments.of(IdentifierFixtures.EmptyItemsPage.class, "auditedItems() does not return its own list"),
                Arguments.of(IdentifierFixtures.WrittenByItsAccessor.class, "matches the naming net"),
                Arguments.of(IdentifierFixtures.WrittenByItsConstructor.class, "matches the naming net"),
                // A record with an allow-listed kind of field is held to a safe toString() too (privacy note 5).
                Arguments.of(IdentifierFixtures.PlantedRow.class, "toString() prints its identifier accessionNo"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("plantedIdentifiedRecords")
    void aPlantedRecordIsRefusedByRule1(Class<?> fixture, String expected) {
        assertThat(rule1Findings(FIXTURES, Map.of()).stream()
                        .filter(finding -> finding.startsWith(fixture.getName() + " ")
                                || finding.startsWith(fixture.getName() + ".")))
                .as(fixture.getSimpleName())
                .anyMatch(finding -> finding.contains(expected));
    }

    /** The accepted controls: an identified record and a page of the right shape give no finding. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(classes = {ReadAuditFixtures.Identified.class, ReadAuditFixtures.IdentifiedPage.class})
    void anAcceptedRecordPassesRule1(Class<?> fixture) {
        assertThat(rule1Findings(FIXTURES, Map.of()).stream()
                        .filter(finding -> finding.startsWith(fixture.getName() + " ")
                                || finding.startsWith(fixture.getName() + ".")))
                .as(fixture.getSimpleName())
                .isEmpty();
    }

    /**
     * Unit S5-U3's privacy review, note 2 (a change to unit M4-C1b's test that widens what rule 1 checks): a net-caught
     * component that is not text is filled with a marker inside (a JSON object, a list, a map), so a generated
     * {@code toString()} that prints it is found; a type that cannot carry a marker fails the build. Each fixture gives
     * exactly its one finding beside the naming net's own (every fixture is outside the allow-list here); the control,
     * whose {@code toString()} prints nothing of its list, gives none.
     */
    static Stream<Arguments> netCaughtComponentsThatAreNotText() {
        String printed = " : toString() prints its identifier ";
        return Stream.of(
                Arguments.of(IdentifierFixtures.NetCaughtJson.class, printed + "patientDetails"),
                Arguments.of(IdentifierFixtures.NetCaughtList.class, printed + "patientCodes"),
                Arguments.of(IdentifierFixtures.NetCaughtMap.class, printed + "accessionNumbers"),
                Arguments.of(
                        IdentifierFixtures.NetCaughtOptional.class,
                        " : the record cannot be built with markers (the net-caught component accessionNo is a"
                                + " java.util.Optional, which cannot carry a marker), so its toString() cannot be"
                                + " checked"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("netCaughtComponentsThatAreNotText")
    void aNetCaughtComponentThatIsNotTextIsHeldToRule1sToStringCheck(Class<?> fixture, String expected) {
        assertThat(rule1Findings(FIXTURES, Map.of()).stream()
                        .filter(finding -> finding.startsWith(fixture.getName() + " ")
                                || finding.startsWith(fixture.getName() + "."))
                        .filter(finding -> !finding.contains(" : matches the naming net, ")))
                .as(fixture.getSimpleName())
                .containsExactly(fixture.getName() + expected);
    }

    @Test
    void aNetCaughtListThatItsToStringHidesPassesRule1() {
        String fixture = IdentifierFixtures.NetCaughtListHidden.class.getName();
        assertThat(rule1Findings(FIXTURES, Map.of()).stream()
                        .filter(finding -> finding.startsWith(fixture + " ") || finding.startsWith(fixture + "."))
                        .filter(finding -> !finding.contains(" : matches the naming net, ")))
                .isEmpty();
        assertThat(netRecords(FIXTURES)).as("it is one rule 1 checks").contains(fixture);
    }

    /**
     * Unit S5-U3's privacy review, note 3, settled by rule 2's walk (option B): the walk enters every record component
     * ({@code walkRecord}), so a record holding {@code SampleRef} two records down, as {@code RowValidator$ValidatedRow}
     * holds one, can never be a declared answer: the walk reaches {@code SampleRef}'s two net-caught components (the
     * accession number, and the patient's sex, on the allow-list for its name), and nothing else is found.
     */
    @Test
    void rule2ReachesASampleRefTwoRecordsDown() {
        String ref = gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef.class.getName();
        String netCaught = " : a component the naming net catches, without @PatientIdentifier, in a declared answer (a"
                + " field on NAMING_NET_ALLOW_LIST may never be answered)";
        assertThat(rule2For(HandlerFixtures.AnswersASampleRefTwoRecordsDown.class, TODAY))
                .containsExactlyInAnyOrder(ref + ".accessionNo" + netCaught, ref + ".patientSex" + netCaught);
    }

    /**
     * Whether the naming net catches the field: its name, or the name a {@code @JsonProperty} writes it under, matched
     * with underscores removed, so {@code PATIENT_CODE} and {@code patient_code} are caught as {@code patientCode} is
     * (stricter than the plan's pattern on the bare name, which misses both).
     */
    static boolean netCatches(JavaField field) {
        List<String> names = new ArrayList<>(List.of(field.getName()));
        field.tryGetAnnotationOfType(JsonProperty.class).ifPresent(property -> names.add(property.value()));
        if (caught(names)) {
            return true;
        }
        if (field.getOwner().isRecord() && !field.getModifiers().contains(JavaModifier.STATIC)) {
            // A record component's explicit accessor or canonical constructor parameter may carry the written name
            // (code review round 1, suggestion 8; round 2, suggestion 1): read by reflection, as rule 2 reads it.
            for (RecordComponent component : field.getOwner().reflect().getRecordComponents()) {
                if (component.getName().equals(field.getName())) {
                    return netCatches(component);
                }
            }
        }
        return false;
    }

    /** {@link #netCatches(JavaField)} for a record component read by reflection (rule 2's walk, the markers). */
    static boolean netCatches(RecordComponent component) {
        List<String> names = new ArrayList<>(List.of(component.getName()));
        JsonProperty onAccessor = component.getAccessor().getAnnotation(JsonProperty.class);
        if (onAccessor != null) {
            names.add(onAccessor.value());
        }
        try {
            JsonProperty onField = component
                    .getDeclaringRecord()
                    .getDeclaredField(component.getName())
                    .getAnnotation(JsonProperty.class);
            if (onField != null) {
                names.add(onField.value());
            }
        } catch (NoSuchFieldException impossible) {
            throw new AssertionError("a record component without its field: " + component, impossible);
        }
        RecordComponent[] components = component.getDeclaringRecord().getRecordComponents();
        Class<?>[] types =
                Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        try {
            java.lang.reflect.Parameter parameter = component
                    .getDeclaringRecord()
                    .getDeclaredConstructor(types)
                    .getParameters()[indexByName(components, component.getName())];
            JsonProperty onParameter = parameter.getAnnotation(JsonProperty.class);
            if (onParameter != null) {
                names.add(onParameter.value());
            }
        } catch (NoSuchMethodException impossible) {
            throw new AssertionError("a record without its canonical constructor: " + component, impossible);
        }
        return caught(names);
    }

    /** The position of the component named {@code name} (record components compare by identity, not by name). */
    private static int indexByName(RecordComponent[] components, String name) {
        for (int i = 0; i < components.length; i++) {
            if (components[i].getName().equals(name)) {
                return i;
            }
        }
        throw new AssertionError("no record component named " + name);
    }

    private static boolean caught(List<String> names) {
        return names.stream()
                .anyMatch(name -> NAMING_NET.matcher(name.replace("_", "")).matches());
    }

    /** Every rule 1 finding of {@code classes}; with today's allow-list, also its stale entries. */
    static List<String> rule1Findings(JavaClasses classes, Map<String, String> allowList) {
        return rule1Findings(classes, allowList, TO_STRING_REVIEWED);
    }

    static List<String> rule1Findings(
            JavaClasses classes, Map<String, String> allowList, Map<String, String> toStringReviewed) {
        List<String> findings = new ArrayList<>();
        Set<String> matched = new HashSet<>();
        for (JavaClass type : classes) {
            for (JavaField field : type.getFields()) {
                if (field.getModifiers().contains(JavaModifier.SYNTHETIC) || !netCatches(field)) {
                    continue;
                }
                String key = type.getName() + "." + field.getName();
                matched.add(key);
                boolean annotated = field.isAnnotatedWith(PatientIdentifier.class);
                if (!annotated && !allowList.containsKey(key)) {
                    findings.add(key + " : matches the naming net, carries no @PatientIdentifier and is not on"
                            + " NAMING_NET_ALLOW_LIST");
                }
                if (annotated && allowList.containsKey(key)) {
                    findings.add(key + " : carries @PatientIdentifier and is on NAMING_NET_ALLOW_LIST (stale)");
                }
            }
        }
        for (String entry : new TreeSet<>(allowList.keySet())) {
            String owner = entry.substring(0, entry.lastIndexOf('.'));
            if (classes.contain(owner) && !matched.contains(entry)) {
                findings.add(entry + " : on NAMING_NET_ALLOW_LIST but no such field matches the net (stale)");
            }
        }
        Set<String> netRecords = netRecords(classes);
        for (String record : netRecords) {
            findings.addAll(identifiedRecordFindings(classes.get(record), toStringReviewed));
        }
        for (String record : new TreeSet<>(toStringReviewed.keySet())) {
            if (!record.startsWith(SEED_PACKAGE)) {
                findings.add(record + " : on TO_STRING_REVIEWED but not a record of the dev seed's package (the list's"
                        + " reason holds for synthetic data of the dev, demo and ci profiles only)");
            }
            if (classes.contain(record) && !netRecords.contains(record)) {
                findings.add(record + " : on TO_STRING_REVIEWED but has no net-caught component (stale)");
            }
        }
        for (String page : auditedPages(classes)) {
            findings.addAll(pageFindings(classes.get(page)));
        }
        return findings;
    }

    /** The records with a {@code @PatientIdentifier} component. */
    static Set<String> identifiedRecords(JavaClasses classes) {
        Set<String> records = new TreeSet<>();
        for (JavaClass type : classes) {
            if (type.isRecord()
                    && type.getFields().stream().anyMatch(field -> field.isAnnotatedWith(PatientIdentifier.class))) {
                records.add(type.getName());
            }
        }
        return records;
    }

    /**
     * The records with a component the naming net catches, annotated or on the allow-list (privacy review, finding
     * 5): each is held to a {@code toString()} without those components' values.
     */
    static Set<String> netRecords(JavaClasses classes) {
        Set<String> records = new TreeSet<>();
        for (JavaClass type : classes) {
            if (type.isRecord()
                    && type.getFields().stream()
                            .anyMatch(field -> !field.getModifiers().contains(JavaModifier.STATIC)
                                    && (field.isAnnotatedWith(PatientIdentifier.class) || netCatches(field)))) {
                records.add(type.getName());
            }
        }
        return records;
    }

    static Set<String> annotatedFields(JavaClasses classes) {
        Set<String> fields = new TreeSet<>();
        for (JavaClass type : classes) {
            for (JavaField field : type.getFields()) {
                if (field.isAnnotatedWith(PatientIdentifier.class)) {
                    fields.add(type.getName() + "." + field.getName());
                }
            }
        }
        return fields;
    }

    /** The classes that implement {@code AuditedPage}. */
    static Set<String> auditedPages(JavaClasses classes) {
        Set<String> pages = new TreeSet<>();
        for (JavaClass type : classes) {
            if (!type.isInterface() && type.isAssignableTo(AuditedPage.class)) {
                pages.add(type.getName());
            }
        }
        return pages;
    }

    /** The records that implement {@code AuditedRecord} (the audit-fact check of {@code ReadAuditFactsIT}). */
    static Set<String> auditedRecords(JavaClasses classes) {
        Set<String> records = new TreeSet<>();
        for (JavaClass type : classes) {
            if (!type.isInterface() && type.isAssignableTo(AuditedRecord.class)) {
                records.add(type.getName());
            }
        }
        return records;
    }

    /**
     * A record with a net-caught or annotated component prints none of their {@code String} values in its
     * {@code toString()}; an identified one (a {@code @PatientIdentifier} component) also implements
     * {@code AuditedRecord}.
     */
    private static List<String> identifiedRecordFindings(JavaClass type, Map<String, String> toStringReviewed) {
        List<String> findings = new ArrayList<>();
        String name = type.getName();
        boolean identified =
                type.getFields().stream().anyMatch(field -> field.isAnnotatedWith(PatientIdentifier.class));
        if (identified && !type.isAssignableTo(AuditedRecord.class)) {
            findings.add(name + " : an identified record that does not implement AuditedRecord");
        }
        if (toStringReviewed.containsKey(name)) {
            if (identified) {
                findings.add(name + " : an identified record on TO_STRING_REVIEWED (never allowed)");
            }
            return findings;
        }
        Class<?> record;
        try {
            record = type.reflect();
        } catch (RuntimeException | LinkageError unloadable) {
            findings.add(name + " : the record cannot be loaded, so its toString() cannot be checked");
            return findings;
        }
        Marked marked;
        try {
            marked = marked(record);
        } catch (AssertionError | ReflectiveOperationException | RuntimeException unbuildable) {
            findings.add(name + " : the record cannot be built with markers (" + unbuildable.getMessage()
                    + "), so its toString() cannot be checked");
            return findings;
        }
        String text = marked.instance().toString();
        for (Map.Entry<String, String> identifier : marked.identifiers().entrySet()) {
            if (text.contains(identifier.getValue())) {
                findings.add(name + " : toString() prints its identifier " + identifier.getKey());
            }
        }
        return findings;
    }

    /** A page's {@code auditedItems()} is its one {@code List} component, the same instance. */
    private static List<String> pageFindings(JavaClass type) {
        List<String> findings = new ArrayList<>();
        String name = type.getName();
        Class<?> page;
        try {
            page = type.reflect();
        } catch (RuntimeException | LinkageError unloadable) {
            return List.of(name + " : the page cannot be loaded, so auditedItems() cannot be checked");
        }
        if (!page.isRecord()) {
            return List.of(name + " : an AuditedPage that is not a record");
        }
        List<RecordComponent> lists = Arrays.stream(page.getRecordComponents())
                .filter(component -> component.getType() == List.class)
                .toList();
        if (lists.size() != 1) {
            return List.of(name + " : an AuditedPage must hold exactly one List component, found " + lists.size());
        }
        try {
            // One element in the list, made with markers (code review, suggestion 3): with an empty list, the JDK's
            // shared empty list would make an auditedItems() returning List.of() look like the same instance.
            if (!(lists.get(0).getGenericType() instanceof ParameterizedType listType)
                    || !(listType.getActualTypeArguments()[0] instanceof Class<?> element)
                    || !element.isRecord()) {
                return List.of(name + " : the page's list is not a List of a record");
            }
            List<Object> one = new ArrayList<>();
            one.add(marked(element).instance());
            Marked marked = marked(page, Map.of(lists.get(0).getName(), one));
            Field items = page.getDeclaredField(lists.get(0).getName());
            items.setAccessible(true);
            Object held = items.get(marked.instance());
            Object audited = ((AuditedPage<?>) marked.instance()).auditedItems();
            if (held != audited) {
                findings.add(name + " : auditedItems() does not return its own list component (the same instance)");
            }
        } catch (AssertionError | ReflectiveOperationException | RuntimeException unbuildable) {
            findings.add(name + " : the page cannot be built (" + unbuildable.getMessage()
                    + "), so auditedItems() cannot be checked");
        }
        return findings;
    }

    /** A record instance with a distinct marker value in each component, and the markers of its identifiers. */
    record Marked(Object instance, Map<String, Object> values, Map<String, String> identifiers) {}

    /**
     * Builds one instance of {@code record} through its canonical constructor (test code, so reflection is allowed),
     * with a distinct value in each component: a marker text in each {@code String}, a distinct {@code UUID} in each
     * {@code UUID}, and a plain value in the others (an empty, mutable list for a list; an empty JSON object for a JSON
     * object). An identifier component that is
     * not a {@code String} cannot carry a marker, so it fails the build (refused, never skipped). A net-caught component
     * that is not text and whose type can carry text (a JSON object or array, a list, a set, a map) is filled with a
     * marker inside, which joins the identifiers its {@code toString()} must not print; any other such type fails the
     * build (privacy review of unit S5-U3, note 2).
     */
    static Marked marked(Class<?> record) throws ReflectiveOperationException {
        return marked(record, Map.of());
    }

    /** {@link #marked(Class)} with the values of some components given (by component name). */
    static Marked marked(Class<?> record, Map<String, Object> given) throws ReflectiveOperationException {
        RecordComponent[] components = record.getRecordComponents();
        Class<?>[] types =
                Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Object[] values = new Object[components.length];
        Map<String, Object> byName = new java.util.LinkedHashMap<>();
        Map<String, String> identifiers = new java.util.LinkedHashMap<>();
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            boolean identifier = component.isAnnotationPresent(PatientIdentifier.class);
            if (identifier && component.getType() != String.class) {
                throw new AssertionError("the identifier " + component.getName() + " is a "
                        + component.getType().getName());
            }
            boolean caught = identifier || netCatches(component);
            boolean filled = caught && !given.containsKey(component.getName()) && component.getType() != String.class;
            if (filled && !carriesNoText(component.getType())) {
                // A net-caught component that is not text (privacy review of unit S5-U3, note 2): a JSON object, an
                // array, a list, a set or a map carries the marker inside; any other type cannot, and fails the build.
                String marker = "marker" + i + "x7q";
                values[i] = containerMarker(component, marker);
                identifiers.put(component.getName(), marker);
            } else {
                values[i] = given.containsKey(component.getName())
                        ? given.get(component.getName())
                        : markerValue(component.getType(), i);
            }
            byName.put(component.getName(), values[i]);
            if (caught && values[i] instanceof String marker) {
                identifiers.put(component.getName(), marker);
            }
        }
        Constructor<?> canonical = record.getDeclaredConstructor(types);
        canonical.setAccessible(true);
        return new Marked(canonical.newInstance(values), byName, identifiers);
    }

    /**
     * The types whose values carry no free text, so a net-caught component of one cannot hold an identifier's text
     * (today's flags such as {@code accession} and keys such as {@code patientId}): primitives, their boxes, ids,
     * numbers, times, dates and enums.
     */
    private static boolean carriesNoText(Class<?> type) {
        return type.isPrimitive()
                || type.isEnum()
                || type == Boolean.class
                || type == Integer.class
                || type == Long.class
                || type == Double.class
                || type == UUID.class
                || type == BigDecimal.class
                || type == Instant.class
                || type == LocalDate.class;
    }

    /**
     * A value of a net-caught component's container type with {@code marker} inside: a JSON object {@code {"m":
     * marker}}, a JSON array {@code [marker]}, a one-element list or set, a one-entry map.
     *
     * @throws AssertionError for a type that cannot carry a marker (the build fails closed, with this message)
     */
    private static Object containerMarker(RecordComponent component, String marker) {
        Class<?> type = component.getType();
        if (JsonNode.class.isAssignableFrom(type) && type.isAssignableFrom(ObjectNode.class)) {
            return JsonNodeFactory.instance.objectNode().put("m", marker);
        }
        if (JsonNode.class.isAssignableFrom(type) && type.isAssignableFrom(ArrayNode.class)) {
            return JsonNodeFactory.instance.arrayNode().add(marker);
        }
        if (type.isAssignableFrom(ArrayList.class)) {
            return new ArrayList<>(List.of(marker));
        }
        if (type.isAssignableFrom(TreeSet.class)) {
            return new TreeSet<>(Set.of(marker));
        }
        if (type.isAssignableFrom(TreeMap.class)) {
            return new TreeMap<>(Map.of("m", marker));
        }
        throw new AssertionError("the net-caught component " + component.getName() + " is a " + type.getName()
                + ", which cannot carry a marker");
    }

    private static Object markerValue(Class<?> type, int index) {
        if (type == String.class) {
            return "marker" + index + "x7q";
        }
        if (type == UUID.class) {
            return new UUID(0x1000_0000_0000_7000L + index, 0x8000_0000_0000_0000L + index);
        }
        if (type == int.class || type == Integer.class) {
            return index + 1;
        }
        if (type == long.class || type == Long.class) {
            return (long) index + 1;
        }
        if (type == boolean.class || type == Boolean.class) {
            return Boolean.FALSE;
        }
        if (type == double.class || type == Double.class) {
            return index + 0.5;
        }
        if (type == BigDecimal.class) {
            return BigDecimal.valueOf(index, 1);
        }
        if (type == Instant.class) {
            return Instant.ofEpochSecond(1_000_000_000L + index);
        }
        if (type == LocalDate.class) {
            return LocalDate.of(2000, 1, 1).plusDays(index);
        }
        if (type == List.class) {
            return new ArrayList<>();
        }
        if (type == Set.class) {
            return new HashSet<>();
        }
        if (type == Map.class) {
            return new TreeMap<>();
        }
        if (JsonNode.class.isAssignableFrom(type) && type.isAssignableFrom(ObjectNode.class)) {
            // A JSON object component (a row's typed cells, unit S5-U3's RowValidator$Candidate): an empty object, so
            // a record that copies its object in its constructor can be built and its toString() checked.
            return JsonNodeFactory.instance.objectNode();
        }
        if (type.isEnum()) {
            return type.getEnumConstants()[0];
        }
        if (type.isPrimitive()) {
            throw new AssertionError("no marker for the primitive " + type.getName());
        }
        return null;
    }

    // =================================================================================================================
    // Rule 4 (M4.6)
    // =================================================================================================================

    /** Rule 3's hook: an entry here without M4.7's rule would be a list nothing reads. */
    @Test
    void rule3HookIsEmptyUntilM47() {
        assertThat(IDENTIFIED_VIEW_ANSWERS)
                .as("rule 3 (M4.7) is built with the first identified view; until then the hook stays empty")
                .isEmpty();
    }

    @Test
    void todaysCodeMeetsRule4() {
        assertThat(rule4Findings(PRODUCTION, REFLECTION_ALLOW_LIST)).isEmpty();
        assertThat(REFLECTION_ALLOW_LIST.values())
                .allSatisfy(reason -> assertThat(reason).isNotBlank());
    }

    /** The positive control: the rule sees today's holders, callers and the one reviewed reflective call. */
    @Test
    void rule4SeesTodaysAuditedAnswersAndTheReviewedReflection() {
        assertThat(controllerFamily(PRODUCTION))
                .contains(APP + "accessioning.internal.SampleController", APP + "results.internal.ResultController");
        assertThat(readAuditCallers(PRODUCTION))
                .containsExactlyInAnyOrder(
                        APP + "accessioning.internal.SampleController#getSample -> detail",
                        APP + "accessioning.internal.SampleController#lookupSample -> denied",
                        APP + "accessioning.internal.SampleController#lookupSample -> detail",
                        APP + "results.internal.ResultController#getResult -> detail",
                        APP + "results.internal.ResultController#listResults -> list");
        assertThat(reflectiveCalls(PRODUCTION)).containsOnlyKeys(REFLECTION_ALLOW_LIST.keySet());
    }

    static Stream<Arguments> plantedHolders() {
        return Stream.of(
                Arguments.of(IdentifierFixtures.CachesAnAudited.class, "a field holds an Audited"),
                Arguments.of(IdentifierFixtures.ServiceReturningAnAudited.class, "returns an Audited"),
                Arguments.of(IdentifierFixtures.OpensAField.class, "AccessibleObject.setAccessible"),
                Arguments.of(IdentifierFixtures.ReachesTheConstructor.class, "ReflectionUtils.accessibleConstructor"),
                Arguments.of(IdentifierFixtures.ReachesTheConstructor.class, "names Audited.class"),
                Arguments.of(IdentifierFixtures.PrivateLookup.class, "MethodHandles.privateLookupIn"),
                Arguments.of(IdentifierFixtures.ServiceCallingDetail.class, "calls ReadAudit.detail"),
                Arguments.of(IdentifierFixtures.BuildsAReadAudited.class, "builds a ReadAudited"),
                Arguments.of(ReadAuditFixtures.HoldsAudited.class, "a field holds an Audited"));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("plantedHolders")
    void aPlantedHolderIsRefusedByRule4(Class<?> fixture, String expected) {
        assertThat(rule4Findings(FIXTURES, Map.of()).stream()
                        .filter(finding -> finding.startsWith(fixture.getName() + " ")
                                || finding.startsWith(fixture.getName() + ".")
                                || finding.startsWith(fixture.getName() + "#")))
                .as(fixture.getSimpleName())
                .anyMatch(finding -> finding.contains(expected));
    }

    /** The constructor is package-private, so the planted call is in {@code identity}'s test package. */
    @Test
    void aConstructorCallOutsideReadAuditIsRefusedByRule4() {
        JavaClasses planted = new ClassFileImporter().importClasses(PlantedAuditedConstruction.class);
        String name = PlantedAuditedConstruction.class.getName();

        assertThat(rule4Findings(planted, Map.of()))
                .contains(
                        name + " : calls Audited's constructor (only ReadAudit makes one)",
                        name + " : references Audited's constructor (only ReadAudit makes one)");
    }

    /** Accepted: a controller's private helper that returns an Audited, and the controllers' own calls. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            classes = {
                ReadAuditFixtures.DetailThroughAHelper.class,
                ReadAuditFixtures.DetailInALambda.class,
                ReadAuditFixtures.ListOfTheAcceptedShape.class
            })
    void anAcceptedControllerPassesRule4(Class<?> fixture) {
        assertThat(rule4Findings(FIXTURES, Map.of()).stream()
                        .filter(finding -> finding.startsWith(fixture.getName() + " ")
                                || finding.startsWith(fixture.getName() + ".")
                                || finding.startsWith(fixture.getName() + "#")))
                .as(fixture.getSimpleName())
                .isEmpty();
    }

    /** The controllers of {@code WebArchitectureTest}'s definition and their own-code supertypes. */
    static Set<String> controllerFamily(JavaClasses classes) {
        Set<String> family = new TreeSet<>();
        for (JavaClass type : classes) {
            if (WebArchitectureTest.isController(type)) {
                family.add(type.getName());
                for (JavaClass supertype : type.getAllRawSuperclasses()) {
                    if (classes.contain(supertype.getName())) {
                        family.add(supertype.getName());
                    }
                }
                for (JavaClass supertype : type.getAllRawInterfaces()) {
                    if (classes.contain(supertype.getName())) {
                        family.add(supertype.getName());
                    }
                }
            }
        }
        return family;
    }

    /** Every call or method reference to ReadAudit's entry points, as {@code class#method -> entry}. */
    static Set<String> readAuditCallers(JavaClasses classes) {
        Set<String> callers = new TreeSet<>();
        for (JavaClass type : classes) {
            for (JavaAccess<?> access : callsAndReferences(type)) {
                if (access.getTargetOwner().getName().equals(READ_AUDIT)
                        && READ_AUDIT_ENTRY_POINTS.contains(access.getName())) {
                    callers.add(attributed(access.getOriginOwner()) + "#"
                            + access.getOrigin().getName() + " -> " + access.getName());
                }
            }
        }
        return callers;
    }

    /** Every reflective call of {@link #BANNED_REFLECTION}, as {@code class#method -> Owner.name(parameters)}, counted. */
    static Map<String, Integer> reflectiveCalls(JavaClasses classes) {
        Map<String, Integer> calls = new TreeMap<>();
        for (JavaClass type : classes) {
            for (JavaAccess<?> access : callsAndReferences(type)) {
                for (Map.Entry<String, Set<String>> banned : BANNED_REFLECTION.entrySet()) {
                    if (banned.getValue().contains(access.getName())
                            && assignable(access.getTargetOwner().getName(), banned.getKey())) {
                        calls.merge(
                                attributed(access.getOriginOwner()) + "#"
                                        + access.getOrigin().getName() + " -> "
                                        + simpleName(banned.getKey()) + "." + access.getName() + "("
                                        + parameters(access) + ")",
                                1,
                                Integer::sum);
                    }
                }
            }
        }
        return calls;
    }

    /** Every rule 4 finding of {@code classes}; with today's reflection list, also its stale entries. */
    static List<String> rule4Findings(JavaClasses classes, Map<String, String> reflectionAllowList) {
        List<String> findings = new ArrayList<>();
        Set<String> controllers = controllerFamily(classes);
        for (JavaClass type : classes) {
            String name = type.getName();
            String owner = attributed(type);
            for (JavaField field : type.getFields()) {
                if (mentionsAudited(field.getType())) {
                    findings.add(name + "." + field.getName() + " : a field holds an Audited");
                }
            }
            for (JavaMethod method : type.getMethods()) {
                boolean entryPoint = name.equals(READ_AUDIT) && READ_AUDIT_ENTRY_POINTS.contains(method.getName());
                if (mentionsAudited(method.getReturnType()) && !entryPoint && !controllers.contains(name)) {
                    findings.add(name + "#" + method.getName()
                            + " : returns an Audited outside ReadAudit's entry points and the controllers");
                }
            }
            boolean mayMention = name.equals(AUDITED) || name.equals(READ_AUDIT) || controllers.contains(name);
            if (!mayMention) {
                for (JavaCodeUnit unit : type.getCodeUnits()) {
                    for (com.tngtech.archunit.core.domain.JavaType parameter : unit.getParameterTypes()) {
                        if (mentionsAudited(parameter)) {
                            findings.add(name + "#" + unit.getName() + " : takes an Audited");
                        }
                    }
                }
                for (com.tngtech.archunit.core.domain.ReferencedClassObject literal :
                        type.getReferencedClassObjects()) {
                    if (literal.getRawType().getName().equals(AUDITED) && !name.equals(AUDITED_OPEN_API)) {
                        findings.add(name + " : names Audited.class (only AuditedOpenApi may, for springdoc)");
                    }
                }
            }
            for (JavaAccess<?> access : type.getConstructorCallsFromSelf()) {
                if (access.getTargetOwner().getName().equals(AUDITED) && !owner.equals(READ_AUDIT)) {
                    findings.add(owner + " : calls Audited's constructor (only ReadAudit makes one)");
                }
                if (access.getTargetOwner().getName().equals(READ_AUDITED) && !owner.equals(READ_AUDIT)) {
                    findings.add(owner + " : builds a ReadAudited (only ReadAudit publishes one)");
                }
            }
            for (JavaAccess<?> access : type.getConstructorReferencesFromSelf()) {
                if (access.getTargetOwner().getName().equals(AUDITED) && !owner.equals(READ_AUDIT)) {
                    findings.add(owner + " : references Audited's constructor (only ReadAudit makes one)");
                }
                if (access.getTargetOwner().getName().equals(READ_AUDITED) && !owner.equals(READ_AUDIT)) {
                    findings.add(owner + " : builds a ReadAudited (only ReadAudit publishes one)");
                }
            }
            for (JavaAccess<?> access : callsAndReferences(type)) {
                if (access.getTargetOwner().getName().equals(READ_AUDIT)
                        && READ_AUDIT_ENTRY_POINTS.contains(access.getName())
                        && !controllers.contains(owner)) {
                    findings.add(owner + " : calls ReadAudit." + access.getName() + " (only the controllers may)");
                }
            }
            for (JavaMethod handler : handlers(type)) {
                for (com.tngtech.archunit.core.domain.JavaType parameter : handler.getParameterTypes()) {
                    if (mentionsAudited(parameter)) {
                        findings.add(name + "#" + handler.getName() + " : a handler parameter mentions Audited");
                    }
                }
            }
        }
        Map<String, Integer> reflective = reflectiveCalls(classes);
        for (Map.Entry<String, Integer> call : reflective.entrySet()) {
            String owner = call.getKey().substring(0, call.getKey().indexOf('#'));
            if (!reflectionAllowList.containsKey(call.getKey())) {
                findings.add(owner + " : a reflective call not on REFLECTION_ALLOW_LIST: " + call.getKey());
            } else if (call.getValue() != 1) {
                findings.add(owner + " : the reviewed reflective call " + call.getKey() + " is made " + call.getValue()
                        + " times, reviewed for 1");
            }
        }
        for (String entry : new TreeSet<>(reflectionAllowList.keySet())) {
            String owner = entry.substring(0, entry.indexOf('#'));
            if (classes.contain(owner) && !reflective.containsKey(entry)) {
                findings.add(entry + " : on REFLECTION_ALLOW_LIST but not made (stale)");
            }
        }
        return findings;
    }

    private static boolean mentionsAudited(com.tngtech.archunit.core.domain.JavaType type) {
        return type.getAllInvolvedRawTypes().stream()
                .anyMatch(raw -> raw.getName().equals(AUDITED));
    }

    private static List<JavaAccess<?>> callsAndReferences(JavaClass type) {
        List<JavaAccess<?>> accesses = new ArrayList<>(type.getMethodCallsFromSelf());
        accesses.addAll(type.getMethodReferencesFromSelf());
        return accesses;
    }

    private static String parameters(JavaAccess<?> access) {
        if (access.getTarget() instanceof com.tngtech.archunit.core.domain.AccessTarget.CodeUnitAccessTarget target) {
            return String.join(
                    ",",
                    target.getRawParameterTypes().stream()
                            .map(JavaClass::getSimpleName)
                            .toList());
        }
        return "?";
    }

    private static String simpleName(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    // =================================================================================================================
    // Round 2 of the unit's reviews
    // =================================================================================================================

    /** {@code TO_STRING_REVIEWED} admits only the dev seed's records (privacy review, round 2, note 2). */
    @Test
    void theToStringListAdmitsOnlyTheSeedsRecords() {
        String production = APP + "accessioning.SampleLookup$SampleRef";

        assertThat(rule1Findings(PRODUCTION, NAMING_NET_ALLOW_LIST, Map.of(production, "planted")))
                .anyMatch(finding -> finding.startsWith(
                        production + " : on TO_STRING_REVIEWED but not a record of the" + " dev seed's package"));
        assertThat(TO_STRING_REVIEWED.keySet())
                .allSatisfy(record -> assertThat(record).startsWith(SEED_PACKAGE));
    }

    /**
     * Spring's own selection of handler methods (code review, round 2, suggestion 3), per web class and context-free:
     * {@code MethodIntrospector.selectMethods} with {@code AnnotatedElementUtils.hasAnnotation} for
     * {@code @RequestMapping}, {@code @ExceptionHandler} and {@code @HttpExchange} gives only methods that rule 2 walks
     * ({@link #handlers}) or that override, generic-aware, a method it walks. Main code and the fixture tree.
     */
    @Test
    void springSelectsNoHandlerRule2Misses() {
        assertThat(springOnlyHandlers(PRODUCTION)).as("main code").isEmpty();
        // Round 2 batch confirm, suggestion 2: the main-code half cannot pass on an empty selection.
        assertThat(PRODUCTION.stream()
                        .filter(ReadAuditArchitectureTest::webClass)
                        .mapToInt(type -> springSelected(type).size())
                        .sum())
                .as("methods Spring selects across the main code's web classes")
                .isGreaterThan(40);
        assertThat(springOnlyHandlers(FIXTURES)).as("the fixture tree").isEmpty();
        assertThat(springSelected(FIXTURES.get(HandlerFixtures.GenericOverride.class)))
                .as(
                        "the control: Spring selects the generic override, which handlers() links only through its supertype")
                .anyMatch(method -> method.getDeclaringClass() == HandlerFixtures.GenericOverride.class);
    }

    static List<String> springOnlyHandlers(JavaClasses classes) {
        List<String> missed = new ArrayList<>();
        for (JavaClass type : classes) {
            if (!webClass(type)) {
                continue;
            }
            List<Method> walked =
                    handlers(type).stream().map(JavaMethod::reflect).toList();
            for (Method selected : springSelected(type)) {
                boolean covered = walked.contains(selected)
                        || walked.stream().anyMatch(handler -> overrides(selected, handler, type.reflect()));
                if (!covered) {
                    missed.add(
                            type.getName() + "#" + selected.getName() + Arrays.toString(selected.getParameterTypes()));
                }
            }
        }
        return missed;
    }

    static Set<Method> springSelected(JavaClass type) {
        return org.springframework.core.MethodIntrospector.selectMethods(
                        type.reflect(), (org.springframework.core.MethodIntrospector.MetadataLookup<Boolean>)
                                method -> HANDLER_ANNOTATION_TYPES.stream()
                                                .anyMatch(annotation ->
                                                        org.springframework.core.annotation.AnnotatedElementUtils
                                                                .hasAnnotation(method, annotation))
                                        ? Boolean.TRUE
                                        : null)
                .keySet();
    }

    private static final List<Class<? extends Annotation>> HANDLER_ANNOTATION_TYPES = List.of(
            org.springframework.web.bind.annotation.RequestMapping.class,
            ExceptionHandler.class,
            org.springframework.web.service.annotation.HttpExchange.class);

    /** Whether {@code method} overrides {@code handler} in {@code in}: same name, parameters equal once resolved. */
    private static boolean overrides(Method method, Method handler, Class<?> in) {
        if (!method.getName().equals(handler.getName())
                || method.getParameterCount() != handler.getParameterCount()
                || !handler.getDeclaringClass().isAssignableFrom(method.getDeclaringClass())) {
            return false;
        }
        for (int i = 0; i < method.getParameterCount(); i++) {
            Class<?> resolved = org.springframework.core.ResolvableType.forMethodParameter(handler, i, in)
                    .resolve();
            if (resolved != method.getParameterTypes()[i]) {
                return false;
            }
        }
        return true;
    }

    // =================================================================================================================
    // Helpers
    // =================================================================================================================

    /**
     * The class a call or a type is attributed to: the nearest enclosing class that is a member or top-level class, so
     * an anonymous or local class counts for the class it is written in.
     */
    static String attributed(JavaClass type) {
        JavaClass current = type;
        while ((current.isAnonymousClass() || current.isLocalClass())
                && current.getEnclosingClass().isPresent()) {
            current = current.getEnclosingClass().get();
        }
        return current.getName();
    }

    /** Whether {@code owner} is {@code listed} or a subtype, by the classes themselves (never by name). */
    static boolean assignable(String owner, String listed) {
        Optional<Class<?>> listedType = load(listed);
        Optional<Class<?>> ownerType = load(owner);
        if (listedType.isEmpty()) {
            throw new AssertionError("a type named by the rules cannot be loaded: " + listed);
        }
        return ownerType.map(type -> listedType.get().isAssignableFrom(type)).orElse(false);
    }

    static Optional<Class<?>> load(String name) {
        if (name.endsWith("[]") || isPrimitive(name)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Class.forName(name, false, ReadAuditArchitectureTest.class.getClassLoader()));
        } catch (ClassNotFoundException | LinkageError unloadable) {
            return Optional.empty();
        }
    }

    private static boolean isPrimitive(String name) {
        return Set.of("boolean", "byte", "char", "short", "int", "long", "float", "double", "void")
                .contains(name);
    }
}
