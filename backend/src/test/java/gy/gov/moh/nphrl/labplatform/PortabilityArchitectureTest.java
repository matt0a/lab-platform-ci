package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import gy.gov.moh.nphrl.labplatform.ai.AiProvider;
import gy.gov.moh.nphrl.labplatform.ai.AiReply;
import gy.gov.moh.nphrl.labplatform.ai.AiRequest;
import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import gy.gov.moh.nphrl.labplatform.email.PlantedEmailType;
import gy.gov.moh.nphrl.labplatform.email.internal.PlantedEmailInternal;
import gy.gov.moh.nphrl.labplatform.files.CorruptObjectException;
import gy.gov.moh.nphrl.labplatform.files.ObjectKey;
import gy.gov.moh.nphrl.labplatform.files.ObjectStore;
import gy.gov.moh.nphrl.labplatform.files.PlantedFilesType;
import gy.gov.moh.nphrl.labplatform.files.StoredObject;
import gy.gov.moh.nphrl.labplatform.files.internal.PlantedFilesInternal;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.jobs.JobsClock;
import gy.gov.moh.nphrl.labplatform.jobs.PlantedJobsType;
import gy.gov.moh.nphrl.labplatform.jobs.internal.PlantedJobsInternal;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;

/**
 * Rules that keep the application portable between hosting targets (plan section 5, "Stage M2: portability seams"), on
 * production classes. Each rule is also run against a deliberately wrong class nested in this test, to prove it can
 * fail, and against a compliant one, to prove it does not fail on everything.
 *
 * <ul>
 *   <li><b>No {@code System.getenv}</b> (plan M2.1). Configuration and secrets reach the code only through Spring's
 *       property sources (environment variables, the secrets directory, configuration files) bound to
 *       {@code @ConfigurationProperties} records, so every setting is in one place ({@code backend/ENVIRONMENT.md}),
 *       is validated at startup, and can come from any target's secret store. A call and a method reference
 *       ({@code System::getenv}) are both caught.
 *   <li><b>The email seam</b> (plan M2.3). No class outside {@code email.internal} depends on a type in it; every other
 *       module uses the email module through its port only ({@link EmailSender} and {@link EmailMessage}); every
 *       production implementation of the port is an adapter inside {@code email.internal}. The alerts module is checked
 *       to really use the port, so the rules are not satisfied by an empty seam. The planted types in
 *       {@code email} and {@code email.internal} live in test sources ({@link PlantedEmailType},
 *       {@link PlantedEmailInternal}), because a nested class here cannot be in another package.
 *   <li><b>The jobs seam</b> (plan M2.4). No class outside {@code jobs.internal} depends on a type in it; every other
 *       module uses the jobs module through its port only ({@link JobQueue}, {@link JobHandler} and, from M2.5a,
 *       {@link JobOutcome}); every production
 *       implementation of {@link JobQueue} is inside {@code jobs.internal}; and only {@code jobs.internal} touches the
 *       {@code job} table: no other main source file holds SQL naming it ({@code FROM}, {@code INTO}, {@code UPDATE},
 *       {@code JOIN}, {@code TABLE} or {@code TRUNCATE} followed by {@code job}). The planted types are
 *       {@link PlantedJobsType} and {@link PlantedJobsInternal}. The queue's clock ({@link JobsClock}, M2.5) is public only
 *       so that a test context can replace it; it is not part of the port, so no main class outside the jobs module may
 *       use it either. Inside {@code jobs.internal} exactly two files hold SQL naming the table: the queue
 *       ({@code JdbcJobQueue}) and, from M2.7, its maintenance ({@code JobMaintenance}), the two classes on the
 *       native-SQL allow-list for it.
 *   <li><b>The files seam</b> (plan M2.12). Every other module uses the files module through its port only
 *       ({@link ObjectStore}, {@link ObjectKey}, {@link StoredObject} and {@link CorruptObjectException}); the planted
 *       public type is {@link PlantedFilesType}. <b>Department authorisation is not in the port</b>: a consumer's
 *       service checks the caller's permission for the department before it builds a key or calls the port, so only the
 *       consumer service classes named in {@link #OBJECT_STORE_CONSUMERS} may use {@link ObjectStore} (a class nested
 *       in a named one counts as that class). The list is empty in stage M2; the first consumer (stage 5) adds itself
 *       here with a {@code DepartmentIsolationIT} case before it ships: every listed name must be a production class
 *       whose simple name appears in {@code DepartmentIsolationIT}'s source (a textual reminder only: it does not prove
 *       that an executable isolation test exists, which stays required). A class that only builds an
 *       {@link ObjectKey} is not a consumer. From M2.13: no class outside {@code files.internal} depends on a type in
 *       it, and every production implementation of {@link ObjectStore} is an adapter inside {@code files.internal} (the
 *       default one, {@code FilesystemObjectStore}, is checked to be there); the planted internal type is
 *       {@link PlantedFilesInternal}.
 *   <li><b>The AI provider port</b> (plan M2.14; the assistant is shelved, D110). The {@code ai} module holds only
 *       {@link AiProvider}, {@link AiRequest} and {@link AiReply}: there is no {@code ai.internal} package (neither in
 *       the classes nor in the sources) and no implementation of {@link AiProvider} in main sources, so there is no
 *       adapter and no bean. Tests use {@code ScriptedAiProvider} only. {@code NoAiServiceInMvpTest} and
 *       {@code EnvironmentAiKeyIT} guard the rest and are unchanged. Since {@link AiProvider} has one method, a lambda
 *       or a method reference is an adapter as well as a class is, and {@code implement} does not see it; so no main
 *       class outside the {@code ai} module may depend on {@link AiProvider} at all unless it is named in
 *       {@link #AI_PORT_USERS}, empty while the assistant is shelved (code review of M2-U5, round 1). That rule sees
 *       a lambda or method reference whose port type appears in the class's signatures, fields or generic arguments,
 *       <b>not one typed as the port only in a local variable</b> (ArchUnit does not read the type an
 *       {@code invokedynamic} returns). So a second rule, on the same list, refuses any use of an {@code ai} type
 *       outside the module, which catches such a lambda when its body builds a reply or reads the request; a body
 *       that names no {@code ai} type is seen by neither (code review of M2-U5, round 2; pinned as a known limit in
 *       {@code knownLimitsOfTheAiRules}).
 *   <li><b>No provider SDK</b> (plan M2.14, cross-cutting). No main class depends on a class in a package of a cloud,
 *       storage, email or AI provider's SDK ({@link #PROVIDER_SDK_PACKAGES}: AWS, MinIO, Resend and the others listed).
 *       A package matches at a package boundary only. Adapters for a provider come with the stage that needs them (plan
 *       section 5, "Out of scope"), and change this list on purpose. The planted SDK class is
 *       {@code io.minio.PlantedMinioClient}, a test-only stand-in in a deny-listed package.
 *   <li><b>No outbound HTTP</b> (privacy review of units M2-U5 and M2-U6b, note U5-4). The SDK list catches names; a
 *       plain HTTP call to a provider's address would pass it. So no main class may use an outbound HTTP client
 *       ({@link #HTTP_CLIENT_PACKAGES}: the JDK's, Spring's {@code RestClient}, {@code RestTemplate},
 *       {@code WebClient}, HTTP interface clients and request factories, Spring Boot 4's client modules, and the usual
 *       libraries), any
 *       {@code java.net} URL connection, or open a {@code java.net.URL} itself, unless it is named in
 *       {@link #HTTP_CLIENT_USERS}: a reviewed allow-list, empty in stage M2. The first adapter that calls a provider
 *       (the email provider's, or an AI adapter after the Director's approval) adds itself there in its own reviewed
 *       step. The forms the reviewer assessed by reading in round 2 are fixtures too: a URL built in one class and
 *       opened in another, {@code URI.toURL().openStream()} split the same way, {@code URLConnection} subtypes, and
 *       injected Spring clients that are never constructed.
 * </ul>
 *
 * <p><b>What these rules see</b> (code review of M2-U5, round 1). The rules of the files seam, the AI port, the SDK
 * deny-list and outbound HTTP are written on ArchUnit's dependencies or accesses, never on calls alone: a dependency
 * includes a method or constructor reference, a field access, a call, an inherited supertype, a parameter, return,
 * field or throws type, a type used only as a generic argument of one of those, an {@code instanceof} check and a
 * class literal; an access includes calls and references. A nested, anonymous or lambda body is checked as part of
 * the class that holds it. The URL openers are matched as accesses ({@code accessTargetWhere}), so
 * {@code url::openStream} is caught as {@code url.openStream()} is. Fixtures show a method reference, a static
 * reference and a type used only as a generic argument. <b>Outside the rules:</b> reflection ({@code Class.forName},
 * {@code Method.invoke}, a type named only in a string, {@code ServiceLoader}); a cast with no access after it; a
 * library on the class path that makes calls without main code naming it (its own auto-configuration); outbound
 * traffic by a process ({@code ProcessBuilder}) or a raw socket ({@code java.net.Socket}, {@code SocketChannel}); a
 * lambda inside one of the three AI types themselves; a lambda typed as the AI port only in a local variable whose body
 * names no {@code ai} type (code review of M2-U5, round 2); and, for outbound HTTP as for any rule of this kind, a
 * client reached by reflection from a name in a string, or a service implementation loaded without main code naming a
 * prohibited type. Each would be a deliberate act, for code review.
 *
 * Stage M2's seam rules end with M2.14; a later stage that adds a port, an adapter or a provider SDK changes them here,
 * on purpose.
 */
class PortabilityArchitectureTest {

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    static final ArchRule NO_SYSTEM_GETENV = noClasses()
            .should()
            .accessTargetWhere(DescribedPredicate.describe(
                    "an access to java.lang.System.getenv",
                    (JavaAccess<?> access) -> access.getName().equals("getenv")
                            && access.getTargetOwner().isEquivalentTo(System.class)))
            .because("settings and secrets reach the code only through @ConfigurationProperties records (plan M2.1)");

    private static final String EMAIL = "gy.gov.moh.nphrl.labplatform.email";
    private static final String EMAIL_INTERNAL = EMAIL + ".internal..";

    static final ArchRule EMAIL_INTERNALS_STAY_INSIDE = noClasses()
            .that()
            .resideOutsideOfPackage(EMAIL_INTERNAL)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(EMAIL_INTERNAL)
            .because("an email adapter is replaced per hosting target without any caller changing (plan M2.3)");

    static final ArchRule OTHER_MODULES_USE_ONLY_THE_EMAIL_PORT = noClasses()
            .that()
            .resideOutsideOfPackage(EMAIL + "..")
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are email module types other than the port (EmailSender, EmailMessage)",
                    (JavaClass target) -> inEmailModule(target)
                            && !target.isEquivalentTo(EmailSender.class)
                            && !target.isEquivalentTo(EmailMessage.class)))
            .because("the email module's public API is its port (plan M2.3)");

    static final ArchRule EMAIL_ADAPTERS_LIVE_IN_EMAIL_INTERNAL = classes()
            .that()
            .implement(EmailSender.class)
            .should()
            .resideInAPackage(EMAIL_INTERNAL)
            .because("adapters are the email module's internals (plan M2.3)");

    private static final String JOBS = "gy.gov.moh.nphrl.labplatform.jobs";
    private static final String JOBS_INTERNAL = JOBS + ".internal..";

    /** The only package whose main sources may hold SQL that names the {@code job} table. */
    private static final String JOBS_INTERNAL_SOURCES = "gy/gov/moh/nphrl/labplatform/jobs/internal/";

    /**
     * SQL naming the {@code job} table (not {@code job_...} or {@code jobs}), in any case: after {@code FROM},
     * {@code INTO}, {@code UPDATE}, {@code JOIN}, {@code TABLE}, {@code TRUNCATE} or {@code USING}, or as a later table
     * of a comma join ({@code FROM sample s, job j}); plain or quoted ({@code "job"}, also escaped in a Java string),
     * with or without {@code public.} (M2.6, M2-U2 privacy review: the quoted name, the comma join and {@code USING}).
     */
    static final Pattern JOB_TABLE_SQL = Pattern.compile("(?i)(?:\\b(?:from|into|update|join|table|truncate|using)\\s+"
            + "(?:only\\s+)?|\\bfrom\\s+(?:[\\w.\\\\\"]+(?:\\s+(?:as\\s+)?\\w+)?\\s*,\\s*)+)"
            + "(?:public\\.)?(?:\\\\?\"job\\\\?\"|job\\b(?![_.]))");

    static final ArchRule JOBS_INTERNALS_STAY_INSIDE = noClasses()
            .that()
            .resideOutsideOfPackage(JOBS_INTERNAL)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(JOBS_INTERNAL)
            .because("the queue's adapter is replaced per hosting target without any producer changing (plan M2.4)");

    static final ArchRule OTHER_MODULES_USE_ONLY_THE_JOBS_PORT = noClasses()
            .that()
            .resideOutsideOfPackage(JOBS + "..")
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are jobs module types other than the port (JobQueue, JobHandler, JobOutcome)",
                    (JavaClass target) -> inModule(target, JOBS)
                            && !target.isEquivalentTo(JobQueue.class)
                            && !target.isEquivalentTo(JobHandler.class)
                            && !target.isEquivalentTo(JobOutcome.class)))
            .because("the jobs module's public API is its port (plan M2.4)");

    static final ArchRule JOB_QUEUES_LIVE_IN_JOBS_INTERNAL = classes()
            .that()
            .implement(JobQueue.class)
            .should()
            .resideInAPackage(JOBS_INTERNAL)
            .because("queue adapters are the jobs module's internals (plan M2.4)");

    private static final String FILES = "gy.gov.moh.nphrl.labplatform.files";

    /**
     * The consumer service classes that may use {@link ObjectStore} (plan M2.12), by fully qualified name. Each one
     * checks the caller's permission for the department before it builds a key or calls the port, and arrives with a
     * {@code DepartmentIsolationIT} case. Empty until stage 5.
     */
    static final Set<String> OBJECT_STORE_CONSUMERS = Set.of();

    /** Where each consumer's isolation case lives (relative to the module directory). */
    static final String DEPARTMENT_ISOLATION_IT =
            "src/test/java/gy/gov/moh/nphrl/labplatform/DepartmentIsolationIT.java";

    static final ArchRule OTHER_MODULES_USE_ONLY_THE_FILES_PORT = noClasses()
            .that()
            .resideOutsideOfPackage(FILES + "..")
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are files module types other than the port"
                            + " (ObjectStore, ObjectKey, StoredObject, CorruptObjectException)",
                    (JavaClass target) -> inModule(target, FILES)
                            && !target.isEquivalentTo(ObjectStore.class)
                            && !target.isEquivalentTo(ObjectKey.class)
                            && !target.isEquivalentTo(StoredObject.class)
                            && !target.isEquivalentTo(CorruptObjectException.class)))
            .because("the files module's public API is its port (plan M2.12)");

    static final ArchRule OBJECT_STORE_CONSUMERS_ONLY = objectStoreUsedOnlyBy(OBJECT_STORE_CONSUMERS);

    private static final String FILES_INTERNAL = FILES + ".internal..";

    static final ArchRule FILES_INTERNALS_STAY_INSIDE = noClasses()
            .that()
            .resideOutsideOfPackage(FILES_INTERNAL)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(FILES_INTERNAL)
            .because("a storage adapter is replaced per hosting target without any caller changing (plan M2.13)");

    static final ArchRule OBJECT_STORES_LIVE_IN_FILES_INTERNAL = classes()
            .that()
            .implement(ObjectStore.class)
            .should()
            .resideInAPackage(FILES_INTERNAL)
            .because("storage adapters are the files module's internals (plan M2.13)");

    private static final String AI = "gy.gov.moh.nphrl.labplatform.ai";

    static final ArchRule NO_AI_ADAPTER = noClasses()
            .should()
            .implement(AiProvider.class)
            .because("the AI assistant is shelved (D110): an adapter needs the Director's approval (D45) and a plan of"
                    + " its own (plan M2.14)");

    /**
     * The main classes outside the {@code ai} module allowed to use or create an {@link AiProvider}, or use any other
     * type of the module (both AI users rules read this list). Empty (D110).
     */
    static final Set<String> AI_PORT_USERS = Set.of();

    static final ArchRule AI_PORT_USED_ONLY_BY_NAMED_USERS = aiPortUsedOnlyBy(AI_PORT_USERS);

    static final ArchRule AI_TYPES_USED_ONLY_BY_NAMED_USERS = aiTypesUsedOnlyBy(AI_PORT_USERS);

    /**
     * Outside the {@code ai} module, only the named classes (and classes nested in them) may depend on
     * {@link AiProvider}: a call to it, a field, parameter, return or generic argument of its type, and a lambda or
     * method reference whose port type appears in one of those (as the fixtures return it) make that dependency.
     * <b>Not seen:</b> a lambda typed as the port only in a local variable ({@code Object adapter() { AiProvider p =
     * request -> ...; return p; }}): ArchUnit 1.4.2 reads neither local variable types nor the type an
     * {@code invokedynamic} returns ({@code knownLimitsOfTheAiRules}). {@link #aiTypesUsedOnlyBy} narrows that gap.
     */
    static ArchRule aiPortUsedOnlyBy(Set<String> users) {
        return noClasses()
                .that()
                .resideOutsideOfPackage(AI + "..")
                .and(DescribedPredicate.describe(
                        "are not named AI port users", (JavaClass type) -> !isNamedOrNestedIn(type, users)))
                .should()
                .dependOnClassesThat()
                .areAssignableTo(AiProvider.class)
                .because("the AI assistant is shelved (D110): a lambda or method reference typed as the port is an"
                        + " adapter that `implement` does not see (code review of M2-U5, round 1)")
                // A fixture named in its own list leaves no class to check; production always has classes.
                .allowEmptyShould(true);
    }

    /**
     * Outside the {@code ai} module, only the named classes (and classes nested in them) may depend on any type of it
     * ({@link AiProvider}, {@link AiRequest} or {@link AiReply}; code review of M2-U5, round 2, suggestion 1). The
     * same list as the port rule ({@link #AI_PORT_USERS}), and a wider net: a lambda typed as the port only in a local
     * variable escapes {@link #aiPortUsedOnlyBy}, but its body is checked with the class that holds it, so it is
     * caught here when the body builds a reply or reads the request. <b>Not seen by either rule:</b> such a lambda
     * whose body names no type of the module (it returns {@code null}, throws, or hands the request on as an
     * {@code Object}); pinned in {@code knownLimitsOfTheAiRules}, for code review.
     */
    static ArchRule aiTypesUsedOnlyBy(Set<String> users) {
        return noClasses()
                .that()
                .resideOutsideOfPackage(AI + "..")
                .and(DescribedPredicate.describe(
                        "are not named AI port users", (JavaClass type) -> !isNamedOrNestedIn(type, users)))
                .should()
                .dependOnClassesThat()
                .resideInAPackage(AI + "..")
                .because("the AI assistant is shelved (D110): a lambda typed as the port only in a local variable"
                        + " escapes the port rule, but not a body that builds a reply or reads the request (code"
                        + " review of M2-U5, round 2)")
                // A fixture named in its own list leaves no class to check; production always has classes.
                .allowEmptyShould(true);
    }

    /**
     * Packages of cloud, storage, email and AI provider SDKs that main code may not depend on (plan M2.14), each
     * matched as itself or with a further {@code .} segment.
     */
    static final List<String> PROVIDER_SDK_PACKAGES = List.of(
            // Amazon Web Services: SDK 2, SDK 1, Amazon's other client libraries (com.amazon, a separate segment from
            // com.amazonaws), Spring Cloud AWS (current and old package).
            "software.amazon",
            "com.amazonaws",
            "com.amazon",
            "io.awspring",
            "org.springframework.cloud.aws",
            // Object storage.
            "io.minio",
            // Email providers.
            "com.resend",
            "com.sendgrid",
            "com.postmarkapp",
            "com.mailgun",
            "net.sargue.mailgun",
            "com.twilio",
            // Other clouds.
            "com.azure",
            "com.microsoft.azure",
            "com.google.cloud",
            // AI services and AI client libraries.
            "com.anthropic",
            "com.openai",
            "com.theokanning.openai",
            "com.google.genai",
            "dev.langchain4j",
            "org.springframework.ai");

    /** Whether the package is one of {@link #PROVIDER_SDK_PACKAGES} or below one (at a package boundary). */
    static boolean isProviderSdk(String packageName) {
        return matchesPackage(PROVIDER_SDK_PACKAGES, packageName);
    }

    /** Whether the package is one of {@code packages} or below one, at a package boundary. */
    static boolean matchesPackage(List<String> packages, String packageName) {
        return packages.stream().anyMatch(sdk -> packageName.equals(sdk) || packageName.startsWith(sdk + "."));
    }

    static final ArchRule NO_PROVIDER_SDK = noClasses()
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are in a cloud, storage, email or AI provider's SDK",
                    (JavaClass target) -> isProviderSdk(target.getPackageName())))
            .because("hosting-dependent code lives behind a port, and an adapter for a provider comes with the stage"
                    + " that needs it (plan M2.14)");

    /**
     * Packages of outbound HTTP clients (privacy note U5-4), each matched as itself or with a further {@code .}
     * segment: the JDK's client, Spring Framework 7's clients ({@code RestClient}, {@code RestTemplate},
     * {@code WebClient}, HTTP interface clients, client request factories and connectors), Spring Boot 4's client
     * modules ({@code spring-boot-restclient}, {@code spring-boot-webclient}, {@code spring-boot-http-client}), and the
     * usual libraries. Server-side HTTP types ({@code org.springframework.http}, {@code org.springframework.web.bind},
     * the servlet API) are not clients and stay allowed.
     */
    static final List<String> HTTP_CLIENT_PACKAGES = List.of(
            "java.net.http",
            "org.springframework.web.client",
            "org.springframework.web.reactive.function.client",
            "org.springframework.web.service.invoker",
            "org.springframework.http.client",
            "org.springframework.boot.restclient",
            "org.springframework.boot.webclient",
            "org.springframework.boot.http.client",
            "org.apache.hc.client5",
            "org.apache.http",
            "okhttp3",
            "org.eclipse.jetty.client",
            "reactor.netty.http.client",
            "feign",
            "retrofit2");

    /** The main classes allowed to make outbound HTTP calls, by fully qualified name; each one reviewed. Empty. */
    static final Set<String> HTTP_CLIENT_USERS = Set.of();

    /** The methods of {@code java.net.URL} that open a connection to what the URL names. */
    static final Set<String> URL_OPENERS = Set.of("openConnection", "openStream", "getContent");

    static final ArchRule NO_OUTBOUND_HTTP = noOutboundHttpExceptIn(HTTP_CLIENT_USERS);

    /** Whether the class is an outbound HTTP client's, or a {@code java.net} URL connection. */
    static boolean isHttpClient(JavaClass target) {
        return matchesPackage(HTTP_CLIENT_PACKAGES, target.getPackageName())
                || (target.getPackageName().equals("java.net")
                        && target.getSimpleName().endsWith("URLConnection"))
                || target.isAssignableTo(URLConnection.class);
    }

    /** Outside the named classes (and classes nested in them), no outbound HTTP client and no URL opened. */
    static ArchRule noOutboundHttpExceptIn(Set<String> users) {
        return noClasses()
                .that(DescribedPredicate.describe(
                        "are not reviewed outbound HTTP users", (JavaClass type) -> !isNamedOrNestedIn(type, users)))
                .should()
                .dependOnClassesThat(DescribedPredicate.describe(
                        "are an outbound HTTP client or a URL connection", (JavaClass target) -> isHttpClient(target)))
                .orShould()
                .accessTargetWhere(DescribedPredicate.describe(
                        "open a java.net.URL (openConnection, openStream, getContent), by a call or a method"
                                + " reference",
                        (JavaAccess<?> access) -> access.getTargetOwner().isEquivalentTo(URL.class)
                                && URL_OPENERS.contains(access.getName())))
                .because("an outbound call could carry data to a provider whose SDK the deny-list does not name; each"
                        + " one is reviewed (privacy review of M2-U5, note U5-4)")
                // A fixture named in its own list leaves no class to check; production always has classes.
                .allowEmptyShould(true);
    }

    /** Outside the files module, only the named classes (and classes nested in them) may depend on the port. */
    static ArchRule objectStoreUsedOnlyBy(Set<String> consumers) {
        return noClasses()
                .that()
                .resideOutsideOfPackage(FILES + "..")
                .and(DescribedPredicate.describe(
                        "are not named object-store consumers",
                        (JavaClass type) -> !isNamedOrNestedIn(type, consumers)))
                .should()
                .dependOnClassesThat()
                .areAssignableTo(ObjectStore.class)
                .because("department authorisation for stored files is checked by the consumer's service before the"
                        + " port is called, so only reviewed consumers may call it (plan M2.12)")
                // A fixture named in its own list leaves no class to check; production always has classes (as
                // DataAccessArchitectureTest's producer rule).
                .allowEmptyShould(true);
    }

    @Test
    void mainCodeNeverReadsTheEnvironmentDirectly() {
        assertThat(PRODUCTION).as("production classes imported").hasSizeGreaterThanOrEqualTo(300);
        NO_SYSTEM_GETENV.check(PRODUCTION);
        assertFails(NO_SYSTEM_GETENV, ReadsOneVariable.class);
        assertFails(NO_SYSTEM_GETENV, ReadsTheWholeEnvironment.class);
        assertFails(NO_SYSTEM_GETENV, ReferencesGetenv.class);
        assertPasses(NO_SYSTEM_GETENV, UsesAnotherSystemMethod.class);
    }

    @Test
    void theEmailModuleIsUsedThroughItsPortOnly() {
        EMAIL_INTERNALS_STAY_INSIDE.check(PRODUCTION);
        OTHER_MODULES_USE_ONLY_THE_EMAIL_PORT.check(PRODUCTION);
        EMAIL_ADAPTERS_LIVE_IN_EMAIL_INTERNAL.check(PRODUCTION);

        assertThat(PRODUCTION.contain(EMAIL + ".internal.LoggingEmailSender"))
                .as("the default adapter is in email.internal")
                .isTrue();
        assertThat(PRODUCTION.stream()
                        .filter(type -> type.getPackageName().startsWith("gy.gov.moh.nphrl.labplatform.alerts"))
                        .flatMap(type -> type.getDirectDependenciesFromSelf().stream())
                        .map(Dependency::getTargetClass)
                        .map(JavaClass::getName))
                .as("the alerts module sends through the port and builds its messages")
                .contains(EmailSender.class.getName(), EmailMessage.class.getName());

        assertFails(EMAIL_INTERNALS_STAY_INSIDE, DependsOnAnEmailInternal.class);
        assertPasses(EMAIL_INTERNALS_STAY_INSIDE, UsesTheEmailPort.class);
        assertFails(OTHER_MODULES_USE_ONLY_THE_EMAIL_PORT, DependsOnAnEmailInternal.class);
        assertFails(OTHER_MODULES_USE_ONLY_THE_EMAIL_PORT, DependsOnAnotherPublicEmailType.class);
        assertPasses(OTHER_MODULES_USE_ONLY_THE_EMAIL_PORT, UsesTheEmailPort.class);
        assertFails(EMAIL_ADAPTERS_LIVE_IN_EMAIL_INTERNAL, AdapterOutsideTheEmailModule.class);
        assertPasses(EMAIL_ADAPTERS_LIVE_IN_EMAIL_INTERNAL, PlantedEmailInternal.class);
    }

    @Test
    void theJobsModuleIsUsedThroughItsPortOnly() {
        JOBS_INTERNALS_STAY_INSIDE.check(PRODUCTION);
        OTHER_MODULES_USE_ONLY_THE_JOBS_PORT.check(PRODUCTION);
        JOB_QUEUES_LIVE_IN_JOBS_INTERNAL.check(PRODUCTION);
        assertThat(PRODUCTION.get(JOBS + ".internal.JdbcJobQueue").isAssignableTo(JobQueue.class))
                .as("the default queue is in jobs.internal")
                .isTrue();

        assertFails(JOBS_INTERNALS_STAY_INSIDE, DependsOnAJobsInternal.class);
        assertPasses(JOBS_INTERNALS_STAY_INSIDE, UsesTheJobsPort.class);
        assertFails(OTHER_MODULES_USE_ONLY_THE_JOBS_PORT, DependsOnAJobsInternal.class);
        assertFails(OTHER_MODULES_USE_ONLY_THE_JOBS_PORT, DependsOnAnotherPublicJobsType.class);
        assertFails(OTHER_MODULES_USE_ONLY_THE_JOBS_PORT, DependsOnTheJobsClock.class);
        assertPasses(OTHER_MODULES_USE_ONLY_THE_JOBS_PORT, UsesTheJobsPort.class);
        assertFails(JOB_QUEUES_LIVE_IN_JOBS_INTERNAL, QueueOutsideTheJobsModule.class);
        assertPasses(JOB_QUEUES_LIVE_IN_JOBS_INTERNAL, PlantedJobsInternal.class);
    }

    @Test
    void theFilesModuleIsUsedThroughItsPortOnlyAndOnlyByNamedConsumers() {
        assertThat(PRODUCTION.contain(FILES + ".ObjectStore"))
                .as("the port is in the files module")
                .isTrue();
        OTHER_MODULES_USE_ONLY_THE_FILES_PORT.check(PRODUCTION);
        OBJECT_STORE_CONSUMERS_ONLY.check(PRODUCTION);
        assertThat(OBJECT_STORE_CONSUMERS)
                .as("no consumer in stage M2; the first one (stage 5) arrives with a DepartmentIsolationIT case")
                .isEmpty();

        assertFails(OTHER_MODULES_USE_ONLY_THE_FILES_PORT, DependsOnAnotherPublicFilesType.class);
        assertPasses(OTHER_MODULES_USE_ONLY_THE_FILES_PORT, UsesTheObjectStore.class);

        // Planted violations of the consumer allow-list: a call through the port, and a class nested in one.
        assertFails(OBJECT_STORE_CONSUMERS_ONLY, UsesTheObjectStore.class);
        assertFails(OBJECT_STORE_CONSUMERS_ONLY, UsesTheObjectStore.Nested.class);
        // Building a key alone is not using the store.
        assertPasses(OBJECT_STORE_CONSUMERS_ONLY, BuildsAKeyOnly.class);
        // An unbound method reference, the port named only as a generic argument: a consumer as well.
        assertFails(OBJECT_STORE_CONSUMERS_ONLY, ReferencesTheObjectStoreOnly.class);
        // The allow-list works: the same class, once named, passes, and so does a class nested in it; another does not.
        ArchRule namingTheFixture = objectStoreUsedOnlyBy(Set.of(UsesTheObjectStore.class.getName()));
        assertPasses(namingTheFixture, UsesTheObjectStore.class);
        assertPasses(namingTheFixture, UsesTheObjectStore.Nested.class);
        assertFails(namingTheFixture, AlsoUsesTheObjectStore.class);
    }

    /**
     * Every consumer on {@link #OBJECT_STORE_CONSUMERS} is a production class whose simple name appears in
     * {@code DepartmentIsolationIT}'s source (pre-review point 8, 14 Dec 2026). With the list empty the real check is
     * vacuous today, so the check itself is proved on a planted list.
     *
     * <p><b>A textual reminder only.</b> A comment, an import or an unrelated class of the same simple name satisfies
     * it; it proves neither that an isolation test exists nor what it asserts. An executable department-isolation test
     * of the consumer (a user of another department is refused, or sees nothing) remains required when the first
     * consumer ships, and is checked in that consumer's review.
     */
    @Test
    void everyObjectStoreConsumerIsAProductionClassWithAnIsolationCase() {
        String isolation = read(NoAiServiceInMvpTest.moduleDirectory().resolve(DEPARTMENT_ISOLATION_IT));
        assertThat(isolation).as("the isolation test's source was read").contains("class DepartmentIsolationIT");
        assertThat(consumerProblems(OBJECT_STORE_CONSUMERS, PRODUCTION, isolation))
                .isEmpty();

        String planted = "class DepartmentIsolationIT {\n    // LabPlatformApplication: a consumer's case\n}\n";
        String named = LabPlatformApplication.class.getName();
        String withoutCase = "gy.gov.moh.nphrl.labplatform.qc.internal.QcBackfill";
        String missing = "gy.gov.moh.nphrl.labplatform.planted.NoSuchImportService";
        assertThat(PRODUCTION.contain(withoutCase))
                .as("the planted class without a case exists")
                .isTrue();
        assertThat(consumerProblems(Set.of(named, withoutCase, missing), PRODUCTION, planted))
                .containsExactly(
                        "not a production class: " + missing,
                        "not named in DepartmentIsolationIT: " + missing,
                        "not named in DepartmentIsolationIT: " + withoutCase);
        assertThat(consumerProblems(Set.of(named), PRODUCTION, planted)).isEmpty();
        // A longer name that holds the simple name is not a mention.
        assertThat(consumerProblems(Set.of(named), PRODUCTION, "// LabPlatformApplicationTests"))
                .containsExactly("not named in DepartmentIsolationIT: " + named);
    }

    /**
     * What is wrong with a consumer list: a name that is not a production class, and a name whose simple class name
     * does not appear as a whole word in {@code DepartmentIsolationIT}'s source. Sorted by name.
     */
    static List<String> consumerProblems(Set<String> consumers, JavaClasses production, String isolationSource) {
        List<String> problems = new ArrayList<>();
        for (String consumer : new TreeSet<>(consumers)) {
            if (!production.contain(consumer)) {
                problems.add("not a production class: " + consumer);
            }
            String simpleName = consumer.substring(consumer.lastIndexOf('.') + 1);
            if (!Pattern.compile("\\b" + Pattern.quote(simpleName) + "\\b")
                    .matcher(isolationSource)
                    .find()) {
                problems.add("not named in DepartmentIsolationIT: " + consumer);
            }
        }
        return problems;
    }

    @Test
    void theFilesAdaptersStayInsideFilesInternal() {
        FILES_INTERNALS_STAY_INSIDE.check(PRODUCTION);
        OBJECT_STORES_LIVE_IN_FILES_INTERNAL.check(PRODUCTION);
        assertThat(PRODUCTION.get(FILES + ".internal.FilesystemObjectStore").isAssignableTo(ObjectStore.class))
                .as("the default adapter is in files.internal")
                .isTrue();

        assertFails(FILES_INTERNALS_STAY_INSIDE, DependsOnAFilesInternal.class);
        assertPasses(FILES_INTERNALS_STAY_INSIDE, UsesTheObjectStore.class);
        assertFails(OTHER_MODULES_USE_ONLY_THE_FILES_PORT, DependsOnAFilesInternal.class);
        assertFails(OBJECT_STORES_LIVE_IN_FILES_INTERNAL, StoreOutsideTheFilesModule.class);
        assertPasses(OBJECT_STORES_LIVE_IN_FILES_INTERNAL, PlantedFilesInternal.class);
    }

    @Test
    void theAiModuleIsThePortOnlyWithNoAdapter() {
        List<String> aiTypes = PRODUCTION.stream()
                .filter(type -> inModule(type, AI))
                .map(JavaClass::getName)
                .filter(name -> !name.endsWith(".package-info"))
                .sorted()
                .toList();
        assertThat(aiTypes)
                .as("the ai module's main types: the port and its two records, nothing else")
                .containsExactly(AiProvider.class.getName(), AiReply.class.getName(), AiRequest.class.getName());
        assertThat(PRODUCTION.stream().filter(type -> inModule(type, AI + ".internal")))
                .as("no ai.internal classes")
                .isEmpty();
        assertThat(NoAiServiceInMvpTest.moduleDirectory()
                        .resolve(NoAiServiceInMvpTest.JAVA_ROOT)
                        .resolve("gy/gov/moh/nphrl/labplatform/ai/internal"))
                .as("no ai.internal sources")
                .doesNotExist();
        NO_AI_ADAPTER.check(PRODUCTION);
        AI_PORT_USED_ONLY_BY_NAMED_USERS.check(PRODUCTION);
        assertThat(AI_PORT_USERS)
                .as("no user of the AI port while the assistant is shelved (D110)")
                .isEmpty();

        assertFails(NO_AI_ADAPTER, AnAiAdapter.class);
        assertPasses(NO_AI_ADAPTER, CallsTheAiPort.class);
        // A lambda or a method reference is an adapter too, and implement() does not see it: the users rule does when
        // the port type is in the class's signatures, as here (a locally typed one: knownLimitsOfTheAiRules).
        assertPasses(NO_AI_ADAPTER, ALambdaAiAdapter.class);
        assertFails(AI_PORT_USED_ONLY_BY_NAMED_USERS, ALambdaAiAdapter.class);
        assertFails(AI_PORT_USED_ONLY_BY_NAMED_USERS, AMethodReferenceAiAdapter.class);
        assertFails(AI_PORT_USED_ONLY_BY_NAMED_USERS, CallsTheAiPort.class);
        assertFails(AI_PORT_USED_ONLY_BY_NAMED_USERS, AnAiAdapter.class);
        // The allow-list works: the same class, once named, passes, and so does what is nested in it; another does not.
        ArchRule namingTheFixture = aiPortUsedOnlyBy(Set.of(ALambdaAiAdapter.class.getName()));
        assertPasses(namingTheFixture, ALambdaAiAdapter.class);
        assertFails(namingTheFixture, AMethodReferenceAiAdapter.class);
    }

    /**
     * The wider AI rule (code review of M2-U5, round 2, suggestion 1): outside the {@code ai} module, no main class
     * uses any of its types unless named in {@link #AI_PORT_USERS}. It catches the lambda typed as the port only in a
     * local variable, which the port rule cannot see, when the body builds a reply or reads the request. The checks
     * are soft, so a planted fault shows every fixture it lets through.
     */
    @Test
    void noMainClassOutsideTheAiModuleUsesAnAiTypeUnlessNamed() {
        AI_TYPES_USED_ONLY_BY_NAMED_USERS.check(PRODUCTION);
        SoftAssertions.assertSoftly(softly -> {
            // The locally typed lambda: its body builds a reply, or reads the request.
            assertFails(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, ALocallyTypedLambdaAiAdapter.class);
            assertFails(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, ALocallyTypedLambdaReadingTheRequest.class);
            // What the port rule sees is seen here too.
            assertFails(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, ALambdaAiAdapter.class);
            assertFails(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, AMethodReferenceAiAdapter.class);
            assertFails(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, AnAiAdapter.class);
            assertFails(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, CallsTheAiPort.class);
            // Not on everything.
            assertPasses(softly, AI_TYPES_USED_ONLY_BY_NAMED_USERS, UsesTheEmailPort.class);
            // The allow-list works: the same class, once named, passes; another does not.
            ArchRule namingTheFixture = aiTypesUsedOnlyBy(Set.of(ALocallyTypedLambdaAiAdapter.class.getName()));
            assertPasses(softly, namingTheFixture, ALocallyTypedLambdaAiAdapter.class);
            assertFails(softly, namingTheFixture, ALocallyTypedLambdaReadingTheRequest.class);
        });
    }

    /**
     * <b>KNOWN LIMITS of the AI rules, pinned: these assertions prove a gap, not protection</b> (code review of
     * M2-U5, round 2, suggestion 1). ArchUnit 1.4.2 reads neither local variable types nor the type an
     * {@code invokedynamic} returns, so a lambda typed as {@link AiProvider} only in a local variable makes no
     * dependency on the port: {@code implement} and the port rule both miss it. The wider rule catches it only through
     * its body; a body that names no {@code ai} type (here it hands the request on as an {@code Object} and returns
     * {@code null}) is seen by no rule. No main code has this form; it is left to code review. If a later ArchUnit
     * sees one of these, this test goes red: move the fixture to the refusals and correct the documentation.
     */
    @Test
    void knownLimitsOfTheAiRules() {
        assertNotSeenKnownLimit(NO_AI_ADAPTER, ALocallyTypedLambdaAiAdapter.class);
        assertNotSeenKnownLimit(AI_PORT_USED_ONLY_BY_NAMED_USERS, ALocallyTypedLambdaAiAdapter.class);
        assertNotSeenKnownLimit(AI_PORT_USED_ONLY_BY_NAMED_USERS, ALocallyTypedLambdaReadingTheRequest.class);
        assertNotSeenKnownLimit(AI_PORT_USED_ONLY_BY_NAMED_USERS, ALocallyTypedLambdaNamingNoAiType.class);
        assertNotSeenKnownLimit(AI_TYPES_USED_ONLY_BY_NAMED_USERS, ALocallyTypedLambdaNamingNoAiType.class);
    }

    @Test
    void mainCodeDependsOnNoProviderSdk() {
        NO_PROVIDER_SDK.check(PRODUCTION);

        assertFails(NO_PROVIDER_SDK, UsesAProviderSdk.class);
        assertFails(NO_PROVIDER_SDK, ReferencesAProviderSdk.class);
        assertFails(NO_PROVIDER_SDK, HoldsAProviderSdkTypeAsAGenericArgumentOnly.class);
        assertPasses(NO_PROVIDER_SDK, UsesTheEmailPort.class);
        assertPasses(NO_PROVIDER_SDK, UsesTheObjectStore.class);

        for (String sdk : List.of(
                "software.amazon.awssdk.services.s3",
                "software.amazon.awssdk.services.sesv2",
                "software.amazon.awssdk.services.sqs",
                "com.amazonaws.services.s3",
                "io.awspring.cloud.s3",
                "io.minio",
                "io.minio.messages",
                "com.resend",
                "com.resend.services.emails",
                "com.sendgrid.helpers.mail",
                "com.azure.storage.blob",
                "com.google.cloud.storage",
                "com.anthropic.client",
                "com.openai.client",
                "dev.langchain4j.model",
                "org.springframework.ai.chat.client",
                // Pre-review point 7 (14 Dec 2026).
                "com.amazon",
                "com.amazon.sqs.javamessaging",
                "com.amazonaws",
                "org.springframework.cloud.aws",
                "org.springframework.cloud.aws.messaging")) {
            assertThat(isProviderSdk(sdk)).as("denied: %s", sdk).isTrue();
        }
        // com.amazon and com.amazonaws are separate segments: neither entry swallows, or is swallowed by, the other.
        assertThat(matchesPackage(List.of("com.amazon"), "com.amazon.sqs")).isTrue();
        assertThat(matchesPackage(List.of("com.amazon"), "com.amazonaws.services.s3"))
                .isFalse();
        assertThat(matchesPackage(List.of("com.amazonaws"), "com.amazonaws.services.s3"))
                .isTrue();
        assertThat(matchesPackage(List.of("com.amazonaws"), "com.amazon.sqs")).isFalse();
        assertThat(matchesPackage(List.of("org.springframework.cloud.aws"), "org.springframework.cloud.function"))
                .isFalse();
        for (String other : List.of(
                "com.amazonx",
                "com.amazonawsx",
                "org.springframework.cloud",
                "org.springframework.cloud.awsx",
                "org.springframework.cloud.function",
                "software.amazonx",
                "io.minion",
                "com.resendx",
                "com.azurefoo",
                "org.springframework.aot.hint",
                "org.springframework.boot",
                "org.springframework.mail",
                "com.google.common.collect",
                "java.net.http",
                "gy.gov.moh.nphrl.labplatform.email",
                "gy.gov.moh.nphrl.labplatform.ai")) {
            assertThat(isProviderSdk(other)).as("not denied: %s", other).isFalse();
        }
    }

    @Test
    void mainCodeMakesNoOutboundHttpCall() {
        NO_OUTBOUND_HTTP.check(PRODUCTION);
        assertThat(HTTP_CLIENT_USERS)
                .as("no outbound HTTP user in stage M2; the first one is reviewed in its own step")
                .isEmpty();

        assertFails(NO_OUTBOUND_HTTP, UsesTheJdkHttpClient.class);
        assertFails(NO_OUTBOUND_HTTP, UsesARestClient.class);
        assertFails(NO_OUTBOUND_HTTP, OpensAUrlConnection.class);
        assertFails(NO_OUTBOUND_HTTP, OpensAUrlStream.class);
        // Method references, never executed: a URL opener and a client factory, each refused as its call is.
        assertFails(NO_OUTBOUND_HTTP, ReferencesUrlOpenStream.class);
        assertFails(NO_OUTBOUND_HTTP, ReferencesUrlOpenConnection.class);
        assertFails(NO_OUTBOUND_HTTP, ReferencesTheJdkHttpClientFactory.class);
        assertFails(NO_OUTBOUND_HTTP, HoldsAnHttpClientAsAGenericArgumentOnly.class);
        ArchRule namingTheReference = noOutboundHttpExceptIn(Set.of(ReferencesUrlOpenStream.class.getName()));
        assertPasses(namingTheReference, ReferencesUrlOpenStream.class);
        assertFails(namingTheReference, ReferencesUrlOpenConnection.class);
        assertPasses(NO_OUTBOUND_HTTP, UsesTheEmailPort.class);
        assertPasses(NO_OUTBOUND_HTTP, UsesAUriOnly.class);
        // The allow-list works: the same class, once named, passes; another does not.
        ArchRule namingTheFixture = noOutboundHttpExceptIn(Set.of(UsesARestClient.class.getName()));
        assertPasses(namingTheFixture, UsesARestClient.class);
        assertFails(namingTheFixture, UsesTheJdkHttpClient.class);

        for (String client : List.of(
                "java.net.http",
                "org.springframework.web.client",
                "org.springframework.web.reactive.function.client",
                "org.springframework.web.service.invoker",
                "org.springframework.http.client",
                "org.springframework.http.client.reactive",
                "org.springframework.boot.restclient",
                "org.springframework.boot.http.client")) {
            assertThat(matchesPackage(HTTP_CLIENT_PACKAGES, client))
                    .as("denied: %s", client)
                    .isTrue();
        }
        for (String server : List.of(
                "java.net",
                "org.springframework.http",
                "org.springframework.http.converter",
                "org.springframework.web.bind.annotation",
                "org.springframework.web.servlet",
                "org.springframework.web.clientx",
                "jakarta.servlet.http")) {
            assertThat(matchesPackage(HTTP_CLIENT_PACKAGES, server))
                    .as("not denied: %s", server)
                    .isFalse();
        }
    }

    /**
     * The outbound HTTP forms the reviewer assessed by reading in code review round 2 (suggestion 2), each as a
     * never-executed fixture, with what the reviewer stated the rule does. The checks are soft, so a planted fault
     * shows every fixture it lets through. <b>Known limit:</b> no rule of this kind (written on dependencies and
     * accesses) sees a client reached by reflection from a name in a string, or a service implementation loaded (for
     * example through {@code ServiceLoader}) without main code naming a prohibited type; those are left to code review.
     */
    @Test
    void theOutboundHttpRuleSeesTheFormsReadInCodeReviewRoundTwo() {
        SoftAssertions.assertSoftly(softly -> {
            // Building a URL (new URL(...) or URL::new) is permitted: it opens nothing. Opening it in another class is
            // caught there.
            assertPasses(softly, NO_OUTBOUND_HTTP, BuildsAUrlOnly.class);
            assertFails(softly, NO_OUTBOUND_HTTP, OpensAUrlBuiltElsewhere.class);
            // URI.toURL().openStream() split across two classes: the conversion passes, the opener is caught.
            assertPasses(softly, NO_OUTBOUND_HTTP, ConvertsAUriToAUrlOnly.class);
            assertFails(softly, NO_OUTBOUND_HTTP, OpensAUrlConvertedElsewhere.class);
            // URLConnection subtypes: the JDK's HTTPS connection (javax.net.ssl, so through assignability, not the
            // java.net name), a home-made subtype (through its supertype), and a class that only uses that subtype
            // (through assignability).
            assertFails(softly, NO_OUTBOUND_HTTP, UsesAnHttpsUrlConnection.class);
            assertFails(softly, NO_OUTBOUND_HTTP, AUrlConnectionSubtype.class);
            assertFails(softly, NO_OUTBOUND_HTTP, UsesAUrlConnectionSubtype.class);
            // Injected Spring clients, never constructed or called: a field, a constructor parameter, another client
            // type as a field, and a class literal.
            assertFails(softly, NO_OUTBOUND_HTTP, HoldsAnInjectedRestClientField.class);
            assertFails(softly, NO_OUTBOUND_HTTP, TakesARestClientInItsConstructor.class);
            assertFails(softly, NO_OUTBOUND_HTTP, HoldsAnInjectedRestTemplateField.class);
            assertFails(softly, NO_OUTBOUND_HTTP, NamesARestClientClassLiteral.class);
        });
    }

    @Test
    void onlyJobsInternalHoldsSqlNamingTheJobTable() {
        Path javaRoot = NoAiServiceInMvpTest.moduleDirectory().resolve(NoAiServiceInMvpTest.JAVA_ROOT);
        List<String> scanned;
        List<String> offenders;
        List<String> insideJobsInternal;
        try (Stream<Path> files = Files.walk(javaRoot)) {
            scanned = files.filter(Files::isRegularFile)
                    .filter(file -> file.toString().endsWith(".java"))
                    .map(file -> javaRoot.relativize(file).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        offenders = scanned.stream()
                .filter(file -> !file.startsWith(JOBS_INTERNAL_SOURCES))
                .filter(file ->
                        JOB_TABLE_SQL.matcher(read(javaRoot.resolve(file))).find())
                .toList();
        insideJobsInternal = scanned.stream()
                .filter(file -> file.startsWith(JOBS_INTERNAL_SOURCES))
                .filter(file ->
                        JOB_TABLE_SQL.matcher(read(javaRoot.resolve(file))).find())
                .toList();

        assertThat(scanned).as("main sources scanned").hasSizeGreaterThanOrEqualTo(300);
        assertThat(offenders)
                .as("main sources outside jobs.internal naming the job table in SQL")
                .isEmpty();
        assertThat(insideJobsInternal)
                .as("the matcher finds the queue's and the maintenance's own SQL (so it is not blind), and no other's")
                .containsExactlyInAnyOrder(
                        JOBS_INTERNAL_SOURCES + "JdbcJobQueue.java", JOBS_INTERNAL_SOURCES + "JobMaintenance.java");

        for (String sql : List.of(
                "INSERT INTO job (id) VALUES (:id)",
                "SELECT id FROM job WHERE status = 'QUEUED'",
                "update job set status = 'DONE'",
                "DELETE FROM public.job WHERE id = :id",
                "SELECT 1 FROM sample s JOIN job j ON j.id = s.id",
                "TRUNCATE job",
                "TRUNCATE TABLE job",
                "UPDATE ONLY job SET attempts = 0",
                "SELECT id\n  FROM job\n WHERE true",
                // M2.6 (M2-U2 privacy review): a quoted name, a comma join and USING.
                "SELECT id FROM \"job\" WHERE true",
                "SELECT 1 FROM public.\"job\"",
                "jdbc.sql(\"SELECT id FROM \\\"job\\\" WHERE true\")",
                "SELECT 1 FROM sample s, job j WHERE j.id = s.id",
                "SELECT 1 FROM sample AS s, result r, job WHERE true",
                "DELETE FROM sample USING job WHERE false")) {
            assertThat(JOB_TABLE_SQL.matcher(sql).find()).as("caught: %s", sql).isTrue();
        }
        for (String other : List.of(
                "SELECT id FROM job_run",
                "SELECT id FROM jobs",
                "SELECT job.id FROM queue",
                "the job table",
                "a job of the department",
                "FROM job.internal",
                "SELECT 1 FROM sample s, job_run j",
                "SELECT 1 FROM sample s, jobs j",
                "SELECT \"job\" FROM queue",
                "using the job queue")) {
            assertThat(JOB_TABLE_SQL.matcher(other).find())
                    .as("not caught: %s", other)
                    .isFalse();
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean inEmailModule(JavaClass type) {
        return inModule(type, EMAIL);
    }

    private static boolean inModule(JavaClass type, String basePackage) {
        return type.getPackageName().equals(basePackage)
                || type.getPackageName().startsWith(basePackage + ".");
    }

    /** Whether the class is one of the named classes or nested (at any depth, lambdas included) in one of them. */
    private static boolean isNamedOrNestedIn(JavaClass type, Set<String> names) {
        String name = type.getName();
        return names.stream().anyMatch(named -> name.equals(named) || name.startsWith(named + "$"));
    }

    private static void assertFails(ArchRule rule, Class<?> fixture) {
        assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture))
                        .getFailureReport()
                        .getDetails())
                .as("%s must be caught by: %s", fixture.getSimpleName(), rule.getDescription())
                .anyMatch(line -> line.contains(fixture.getName()));
    }

    private static void assertPasses(ArchRule rule, Class<?> fixture) {
        assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture)).hasViolation())
                .as("%s must not be caught by: %s", fixture.getSimpleName(), rule.getDescription())
                .isFalse();
    }

    private static void assertFails(SoftAssertions softly, ArchRule rule, Class<?> fixture) {
        softly.assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture))
                        .getFailureReport()
                        .getDetails())
                .as("%s must be caught by: %s", fixture.getSimpleName(), rule.getDescription())
                .anyMatch(line -> line.contains(fixture.getName()));
    }

    private static void assertPasses(SoftAssertions softly, ArchRule rule, Class<?> fixture) {
        softly.assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture))
                        .hasViolation())
                .as("%s must not be caught by: %s", fixture.getSimpleName(), rule.getDescription())
                .isFalse();
    }

    /**
     * Pins a KNOWN LIMIT: the rule does not see the fixture, although the fixture is a form the rule is meant to
     * refuse. This proves a gap, not compliance.
     */
    private static void assertNotSeenKnownLimit(ArchRule rule, Class<?> fixture) {
        assertThat(rule.evaluate(new ClassFileImporter().importClasses(fixture)).hasViolation())
                .as(
                        "KNOWN LIMIT: %s is expected NOT to be seen by: %s (if it is seen now, the limit is gone:"
                                + " move the fixture to the refusals and correct the documentation)",
                        fixture.getSimpleName(), rule.getDescription())
                .isFalse();
    }

    /** Planted violation: reads one variable. Never called. */
    static final class ReadsOneVariable {
        String read() {
            return System.getenv("PLANTED_VARIABLE");
        }
    }

    /** Planted violation: reads every variable. Never called. */
    static final class ReadsTheWholeEnvironment {
        Map<String, String> read() {
            return System.getenv();
        }
    }

    /** Planted violation: a method reference, not a call. Never called. */
    static final class ReferencesGetenv {
        Function<String, String> reader() {
            return System::getenv;
        }
    }

    /** Compliant: other {@code System} methods are not this rule's concern. Never called. */
    static final class UsesAnotherSystemMethod {
        Supplier<String> reader() {
            return System::lineSeparator;
        }
    }

    /** Planted violation: depends on a type inside {@code email.internal}. Never called. */
    static final class DependsOnAnEmailInternal {
        EmailSender sender() {
            return new PlantedEmailInternal();
        }
    }

    /** Planted violation: depends on a public email type that is not the port. Never called. */
    static final class DependsOnAnotherPublicEmailType {
        String read() {
            return PlantedEmailType.planted();
        }
    }

    /** Planted violation: an email adapter outside {@code email.internal}. Never called. */
    static final class AdapterOutsideTheEmailModule implements EmailSender {
        @Override
        public void send(EmailMessage message) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }
    }

    /** Compliant: builds a message and sends it through the port. Never called. */
    static final class UsesTheEmailPort {
        void send(EmailSender sender) {
            sender.send(new EmailMessage("alert-email/fixture", "subject", "body", "Lab head"));
        }
    }

    /** Planted violation: depends on a type inside {@code jobs.internal}. Never called. */
    static final class DependsOnAJobsInternal {
        JobQueue queue() {
            return new PlantedJobsInternal();
        }
    }

    /** Planted violation: depends on a public jobs type that is not the port. Never called. */
    static final class DependsOnAnotherPublicJobsType {
        String read() {
            return PlantedJobsType.planted();
        }
    }

    /** Planted violation: another module reads the queue's clock (M2.5). Never called. */
    static final class DependsOnTheJobsClock {
        java.time.Instant read(JobsClock clock) {
            return clock.now();
        }
    }

    /** Planted violation: a queue adapter outside {@code jobs.internal}. Never called. */
    static final class QueueOutsideTheJobsModule implements JobQueue {
        @Override
        public Optional<UUID> enqueue(UUID departmentId, String kind, Record payload, String dedupeKey) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }
    }

    /**
     * Compliant: enqueues through the port and declares a handler that returns an outcome (all three public types,
     * M2.5a). Never called.
     */
    static final class UsesTheJobsPort implements JobHandler<UsesTheJobsPort.Payload> {

        record Payload(UUID id) {}

        Optional<UUID> enqueue(JobQueue queue, UUID departmentId) {
            return queue.enqueue(departmentId, "fixture-kind", new Payload(departmentId), null);
        }

        @Override
        public String kind() {
            return "fixture-kind";
        }

        @Override
        public java.util.Set<gy.gov.moh.nphrl.labplatform.identity.Permission> taskPermissions() {
            return java.util.Set.of(gy.gov.moh.nphrl.labplatform.identity.Permission.ALERT_READ);
        }

        @Override
        public Class<Payload> payloadType() {
            return Payload.class;
        }

        @Override
        public JobOutcome handle(Payload payload) {
            return payload.id() == null ? JobOutcome.doneWith("FIXTURE_SKIPPED") : JobOutcome.done();
        }
    }

    /** Planted violation: depends on a public files type that is not the port. Never called. */
    static final class DependsOnAnotherPublicFilesType {
        String read() {
            return PlantedFilesType.planted();
        }
    }

    /**
     * Uses the port only (compliant with the port rule), but is no named consumer (a planted violation of the consumer
     * allow-list, unless a test names it). Never called.
     */
    static final class UsesTheObjectStore {
        Optional<StoredObject> read(ObjectStore store) {
            try {
                return store.get(ObjectKey.of("micro/imports/fixture"));
            } catch (CorruptObjectException e) {
                return Optional.empty();
            }
        }

        /** A class nested in the fixture that uses the port too. Never called. */
        static final class Nested {
            boolean exists(ObjectStore store) {
                return store.exists(ObjectKey.of("micro/imports/fixture"));
            }
        }
    }

    /** Another class that uses the port: not covered by naming {@link UsesTheObjectStore}. Never called. */
    static final class AlsoUsesTheObjectStore {
        boolean delete(ObjectStore store) {
            return store.delete(ObjectKey.of("micro/imports/fixture"));
        }
    }

    /** Planted violation: depends on a type inside {@code files.internal}. Never called. */
    static final class DependsOnAFilesInternal {
        ObjectStore store() {
            return new PlantedFilesInternal();
        }
    }

    /** Planted violation: a storage adapter outside {@code files.internal}. Never called. */
    static final class StoreOutsideTheFilesModule implements ObjectStore {
        @Override
        public void put(ObjectKey key, java.io.InputStream content, long length, String contentType) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }

        @Override
        public Optional<StoredObject> get(ObjectKey key) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }

        @Override
        public boolean delete(ObjectKey key) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }

        @Override
        public boolean exists(ObjectKey key) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }
    }

    /** Planted violation: an AI adapter in main code (D110). Never called. */
    static final class AnAiAdapter implements AiProvider {
        @Override
        public AiReply ask(AiRequest request) {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }
    }

    /** Compliant with the adapter rule: uses the port without implementing it. Never called. */
    static final class CallsTheAiPort {
        String answer(AiProvider provider) {
            return provider.ask(new AiRequest("Volume last week?")).text();
        }
    }

    /** Planted violation: depends on a class in a deny-listed SDK package (a test-only stand-in). Never called. */
    static final class UsesAProviderSdk {
        String read() {
            return io.minio.PlantedMinioClient.planted();
        }
    }

    /** Planted violation: the JDK's HTTP client. Never called. */
    static final class UsesTheJdkHttpClient {
        Object client() {
            return java.net.http.HttpClient.newHttpClient();
        }
    }

    /** Planted violation: Spring's {@code RestClient}. Never called. */
    static final class UsesARestClient {
        Object client() {
            return org.springframework.web.client.RestClient.create();
        }
    }

    /** Planted violation: a URL connection. Never called. */
    static final class OpensAUrlConnection {
        URLConnection open(URL url) throws IOException {
            return url.openConnection();
        }
    }

    /** Planted violation: a URL opened as a stream (no connection type named). Never called. */
    static final class OpensAUrlStream {
        java.io.InputStream open(URL url) throws IOException {
            return url.openStream();
        }
    }

    /** Compliant: a {@code java.net.URI}, as the problem types use, is no connection. Never called. */
    static final class UsesAUriOnly {
        String type() {
            return java.net.URI.create("urn:nphrl:problem").toString();
        }
    }

    /** Planted violation: an AI adapter as a lambda, which {@code implement} does not see. Never called. */
    static final class ALambdaAiAdapter {
        AiProvider adapter() {
            return request -> new AiReply("planted");
        }
    }

    /** Planted violation: an AI adapter as a method reference. Never called. */
    static final class AMethodReferenceAiAdapter {
        AiProvider adapter() {
            return AMethodReferenceAiAdapter::answer;
        }

        private static AiReply answer(AiRequest request) {
            return new AiReply("planted");
        }
    }

    /** Planted violation: {@code URL::openStream}, a method reference, never executed. */
    static final class ReferencesUrlOpenStream {
        Callable<InputStream> read(URL url) {
            return url::openStream;
        }
    }

    /** Planted violation: {@code URL::openConnection} as an unbound method reference, never executed. */
    static final class ReferencesUrlOpenConnection {
        interface Opener {
            Object open(URL url) throws IOException;
        }

        Opener opener() {
            return URL::openConnection;
        }
    }

    /** Planted violation: the JDK client's factory as a static method reference, never executed. */
    static final class ReferencesTheJdkHttpClientFactory {
        Supplier<?> factory() {
            return java.net.http.HttpClient::newHttpClient;
        }
    }

    /** Planted violation: an HTTP client type used only as a generic argument. Never called. */
    static final class HoldsAnHttpClientAsAGenericArgumentOnly {
        Optional<java.net.http.HttpClient> client() {
            return Optional.empty();
        }
    }

    /** Planted violation: a deny-listed SDK's method as a static method reference, never executed. */
    static final class ReferencesAProviderSdk {
        Supplier<String> planted() {
            return io.minio.PlantedMinioClient::planted;
        }
    }

    /** Planted violation: a deny-listed SDK's type used only as a generic argument. Never called. */
    static final class HoldsAProviderSdkTypeAsAGenericArgumentOnly {
        List<io.minio.PlantedMinioClient> clients() {
            return List.of();
        }
    }

    /** Planted violation of the consumer allow-list: an unbound reference to the port. Never called. */
    static final class ReferencesTheObjectStoreOnly {
        BiFunction<ObjectStore, ObjectKey, Boolean> existence() {
            return ObjectStore::exists;
        }
    }

    /** Compliant with the consumer allow-list: builds a key, never touches the store. Never called. */
    static final class BuildsAKeyOnly {
        ObjectKey key() {
            return ObjectKey.of("micro/imports/fixture");
        }
    }

    /**
     * Planted violation: an AI adapter as a lambda typed as the port only in a local variable; the class's signatures
     * name {@code Object} only. The port rule cannot see it (a known limit); the wider rule sees the reply its body
     * builds. Never called.
     */
    static final class ALocallyTypedLambdaAiAdapter {
        Object adapter() {
            AiProvider provider = request -> new AiReply("planted");
            return provider;
        }
    }

    /**
     * Planted violation: as {@link ALocallyTypedLambdaAiAdapter}, but the body reads the question and hands it on
     * (builds no reply). Never called.
     */
    static final class ALocallyTypedLambdaReadingTheRequest {
        Object adapter(Consumer<String> sink) {
            AiProvider provider = request -> {
                sink.accept(request.question());
                return null;
            };
            return provider;
        }
    }

    /**
     * A KNOWN LIMIT, not compliance: a lambda typed as the port only in a local variable whose body names no {@code ai}
     * type (it hands the request on as an {@code Object}). No rule here sees it. Never called.
     */
    static final class ALocallyTypedLambdaNamingNoAiType {
        Object adapter(Consumer<Object> sink) {
            AiProvider provider = request -> {
                sink.accept(request);
                return null;
            };
            return provider;
        }
    }

    /** Compliant: builds a URL (a constructor call and a constructor reference) and opens nothing. Never called. */
    @SuppressWarnings("deprecation") // URL's constructors are deprecated since Java 20; this fixture names them.
    static final class BuildsAUrlOnly {
        interface UrlMaker {
            URL make(String spec) throws MalformedURLException;
        }

        URL url() throws MalformedURLException {
            return new URL("https://example.invalid/fixture");
        }

        UrlMaker maker() {
            return URL::new;
        }
    }

    /** Planted violation: opens a URL that another class built ({@code getContent}). Never called. */
    static final class OpensAUrlBuiltElsewhere {
        Object read() throws IOException {
            return new BuildsAUrlOnly().url().getContent();
        }
    }

    /** Compliant: converts a {@code URI} to a {@code URL} and opens nothing. Never called. */
    static final class ConvertsAUriToAUrlOnly {
        URL url() throws MalformedURLException {
            return URI.create("https://example.invalid/fixture").toURL();
        }
    }

    /** Planted violation: opens, as a stream, a URL that another class converted from a {@code URI}. Never called. */
    static final class OpensAUrlConvertedElsewhere {
        InputStream read() throws IOException {
            return new ConvertsAUriToAUrlOnly().url().openStream();
        }
    }

    /**
     * Planted violation: the JDK's HTTPS connection, in {@code javax.net.ssl} (not named like a {@code java.net}
     * connection). Never called.
     */
    static final class UsesAnHttpsUrlConnection {
        int status(javax.net.ssl.HttpsURLConnection connection) throws IOException {
            return connection.getResponseCode();
        }
    }

    /** Planted violation: a home-made {@code URLConnection} subtype. Never called. */
    static final class AUrlConnectionSubtype extends URLConnection {
        AUrlConnectionSubtype(URL url) {
            super(url);
        }

        @Override
        public void connect() {
            throw new UnsupportedOperationException("architecture fixture, never called");
        }
    }

    /**
     * Planted violation: uses the home-made subtype only; no {@code java.net} connection type is named. Never called.
     */
    static final class UsesAUrlConnectionSubtype {
        Object connection(URL url) {
            return new AUrlConnectionSubtype(url);
        }
    }

    /** Planted violation: an injected {@code RestClient} held in a field, never constructed or called. */
    static final class HoldsAnInjectedRestClientField {
        private org.springframework.web.client.RestClient client;

        boolean ready() {
            return client != null;
        }
    }

    /** Planted violation: a {@code RestClient} taken as a constructor parameter only, never stored or called. */
    static final class TakesARestClientInItsConstructor {
        private final boolean ready;

        TakesARestClientInItsConstructor(org.springframework.web.client.RestClient client) {
            this.ready = client != null;
        }

        boolean ready() {
            return ready;
        }
    }

    /** Planted violation: an injected {@code RestTemplate} held in a field, never constructed or called. */
    static final class HoldsAnInjectedRestTemplateField {
        private org.springframework.web.client.RestTemplate template;

        boolean ready() {
            return template != null;
        }
    }

    /** Planted violation: a {@code RestClient} named only as a class literal. Never called. */
    static final class NamesARestClientClassLiteral {
        Class<?> type() {
            return org.springframework.web.client.RestClient.class;
        }
    }
}
