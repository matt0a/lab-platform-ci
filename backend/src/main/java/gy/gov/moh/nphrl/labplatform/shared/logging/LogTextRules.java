package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The table of known lines (plan M2.6c, Amendment 13, measure 4): lines that a library BUILDS from an exception's text
 * before it logs them, on a path that can carry record data (form (3) of the amendment). On these lines the exception's
 * text is withheld or cut off; the rest of the line is kept, so the operator still sees what failed.
 *
 * <p><b>Where it runs, and in what order.</b> {@link RedactedEvent} applies it to the safe text of the copy: first
 * {@link SafeText} and the message-free throwable proxies, then these rules on the safe text, then, at the encoder,
 * {@link IdentifierScrubber} on the rendered line. The rules are keyed on the ORIGINAL logger name, read before the
 * copy's name is scrubbed (correction 3). For the library loggers below the two names are the same, because no key of
 * a row holds a hyphen, but the rules do not rely on that. They apply at every level. The fallback event of
 * {@link RedactingAppender} carries a fixed text and passes no rule.
 *
 * <p><b>What it is, and what it is not.</b> A list read from the libraries' sources, so it can miss a line. The
 * guarantee for patient codes and accession numbers does not rest on it (that is the scrubber's); it protects record
 * text that is not identifier-shaped, such as a value the database server quotes in its message. Each row was read
 * from the class and version named with it. {@code LoggedLibrariesVersionTest} fails when a version changes and says
 * which classes to read again; {@code PackagedLibrariesIT} fails when any packaged jar changes, and says how to repeat
 * the sweep of 11 Dec 2026 ({@code .reviews/evidence/log-sweep-2026-12-11/}) for it.
 *
 * <p><b>Why a table at all (correction 4).</b> A throwable passed as a format ARGUMENT stays an object only for a
 * library that logs through SLF4J itself (Spring Modulith, HikariCP, the JSON-schema validator, Micrometer). Through
 * commons-logging (all of Spring), jboss-logging (Hibernate, except a parameter marked as the cause),
 * {@code java.util.logging} (the driver, Tomcat) and the Log4j API (POI) the text is built before logback sees it, so
 * the appender's handling of arguments never applies; a line that puts an exception into its text is covered only
 * here. Rows (a) to (g) are the database path's (10 Dec 2026); rows (h) to (l) come from the sweep of the whole
 * packaged class path (11 Dec 2026).
 *
 * <h2>The rows</h2>
 *
 * <ul>
 *   <li><b>(a) {@code org.hibernate.orm.jdbc.error}</b>, Hibernate ORM 7.4.13.Final.
 *       {@code SqlExceptionHelper.logExceptions} writes at WARN, for each distinct exception of the chain, two lines
 *       through {@code SQLExceptionLogging.ERROR_LOG} (logger {@code SubSystemLogging.BASE + ".jdbc.error"}, where
 *       {@code BASE} is {@code org.hibernate.orm}). First the code line, {@code logErrorCodes}, declared as
 *       {@code "ErrorCode: %s, SQLState: %s"} with id 247 and project code {@code HHH}; the generated logger
 *       {@code SQLExceptionLogging_$logger} holds it as {@code "HHH000247: ErrorCode: %s, SQLState: %s"}. Then
 *       {@code ERROR_LOG.warn(sqlException.getMessage())}, whose whole text is the driver's message. jboss-logging
 *       3.6.3.Final ({@code Slf4jLocationAwareLogger.doLogf}) formats the text with {@code String.format} before
 *       logback sees it, so the event's message is the finished line and has no arguments. Kept: only a text that is
 *       exactly the code line: {@code HHH000247: ErrorCode: }, a decimal integer with no sign and no leading zero,
 *       {@code , SQLState: }, and {@code null} or up to five characters of {@code 0-9A-Z}. Any other text on this
 *       logger becomes {@value #DATABASE_MESSAGE_WITHHELD}. (At DEBUG the same logger writes
 *       {@code ERROR_LOG.debug(message, sqlException)}; that is below the floor, and would be withheld here too.)
 *   <li><b>(b) {@code org.hibernate.orm.jdbc.warn}</b>, the same version.
 *       {@code SqlExceptionHelper.StandardWarningHandler.handleWarning} writes {@code WARNING_LOG.logErrorCodes(...)}
 *       (the same code line) and {@code WARNING_LOG.warn(warning.getMessage())}, the warning's whole text. The same
 *       rule as (a). (The handler's {@code logWarning(description, message)}, which would write
 *       {@code "SQL Warning Code: <n>, SQLState: <s>"}, is not reached: the handler overrides {@code handleWarning} as
 *       final. Such a text would be withheld by the same rule.)
 *   <li><b>(c) {@code org.hibernate.orm.jdbc}</b>, the same version.
 *       {@code JdbcLogging.unableToObtainConnectionMetadata}, at WARN, called from {@code JdbcEnvironmentInitiator},
 *       declared as {@code "Could not obtain connection metadata: %s"} with id 100045 and held by the generated
 *       {@code JdbcLogging_$logger} as {@code "HHH100045: Could not obtain connection metadata: %s"}, where {@code %s}
 *       is the {@code SQLException}'s {@code toString()}, its message included. A text starting {@code HHH100045:} is
 *       cut after {@code Could not obtain connection metadata}. If those words do not follow the id, the text becomes
 *       {@code HHH100045: [message withheld]}.
 *   <li><b>(d) loggers starting {@code org.apache.catalina.core.ContainerBase.}</b>, Tomcat 11.0.27.
 *       {@code StandardWrapperValve.invoke}, catching a {@code ServletException}, writes at ERROR on the container's
 *       logger ({@code ContainerBase.getLogName()}: {@code org.apache.catalina.core.ContainerBase.} and the container
 *       names in brackets, for example {@code [Tomcat].[localhost].[/].[dispatcherServlet]}) the text of
 *       {@code standardWrapper.serviceExceptionRoot} in {@code org/apache/catalina/core/LocalStrings.properties}:
 *       {@code "Servlet.service() for servlet [{0}] in context with path [{1}] threw exception [{2}] with root cause"},
 *       where {@code {2}} is the servlet exception's message. Spring Framework 7.0.10's {@code FrameworkServlet} builds
 *       that message as {@code "Request processing failed: " + ex}, the unhandled exception's {@code toString()}. The
 *       root cause is attached as the throwable (and redacted by the appender). A text starting
 *       {@code Servlet.service() for servlet [} and holding {@code threw exception [} is cut after the first
 *       {@code threw exception}, and {@code " [message withheld]"} is added. (Correction 4:) Tomcat reads this text in
 *       the JVM's default locale (its {@code es}, {@code fr}, {@code ja}, {@code ko}, {@code ru} and {@code zh_CN}
 *       bundles word it otherwise; the {@code de}, {@code cs} and {@code pt_BR} bundles of 11.0.27 have no entry for
 *       it and fall back to English), while Spring builds the bracketed part in English whatever the locale. (Correction
 *       5:) those translated bundles are in Tomcat's sources; the packaged {@code tomcat-embed-core-11.0.27.jar} holds
 *       English bundles only (no {@code LocalStrings_*} file), so in this build Tomcat's lines are English in any
 *       locale, and the other wordings are cases of the rule's text, not lines this build writes. So on
 *       these loggers the row ALSO applies to a text that holds {@value #REQUEST_PROCESSING_FAILED}: it is cut at that
 *       bracket and {@code [message withheld]} is added. Where both apply, the earlier cut is taken. A servlet other
 *       than Spring's in a JVM started in another language is outside the row; the application has none.
 *       <b>English bundles (the early privacy read of this step):</b> a start through
 *       {@code LabPlatformApplication.main} makes the default locale English when its language is not English
 *       ({@code useEnglishUnlessAlready}), so Tomcat's messages are English there and the rows that match Tomcat's
 *       wording apply. A JVM that hosts the application another way (a test, an embedding) keeps its own language,
 *       and there, in another language and with a translated Tomcat bundle on its class path, those rows do not apply
 *       (row (d) still cuts at Spring's bracket; row (l) does
 *       not depend on wording).
 *   <li><b>(e) loggers starting {@code org.springframework.}</b>, Spring Framework 7.0.10.
 *       {@code AbstractApplicationContext.refresh}, catching a failure, writes at WARN on the context's own class as
 *       logger ({@code LogFactory.getLog(getClass())})
 *       {@code "Exception encountered during context initialization - " + "cancelling refresh attempt: " + ex}, the
 *       exception's {@code toString()}: its class name, {@code ": "} and its message, which for a failed bean holds
 *       the message of whatever the bean's creation threw. Kept: that prefix and the class name that follows it
 *       when the class name is followed by {@code :} or by the end of the text (the two forms
 *       {@code Throwable.toString()} gives), then {@code " [message withheld]"}. Nothing else after the prefix is kept.
 *       The class name is a QUALIFIED name ({@link #CLASS_NAME}: at least one dot, each segment a Java identifier),
 *       a tightening of the approved "letters, digits, {@code .}, {@code $}, {@code _}" (the early privacy read of
 *       M2.6c), which rows (g), (i) and (k) share.
 *   <li><b>(f) loggers starting {@code org.springframework.orm.jpa.}</b>, Spring Framework 7.0.10.
 *       {@code AbstractEntityManagerFactoryBean.buildNativeEntityManagerFactory} writes at ERROR on its own class (in
 *       the application, {@code LocalContainerEntityManagerFactoryBean})
 *       {@code "Failed to initialize JPA EntityManagerFactory: " + ex.getMessage()}. Kept: the prefix, then
 *       {@code [message withheld]}.
 *   <li><b>(g) the three Spring MVC resolver loggers</b>, Spring Framework 7.0.10 and Spring Boot 4.1.2.
 *       {@code AbstractHandlerExceptionResolver.logException} writes at WARN on its warn logger
 *       {@code buildLogMessage(ex, request)}: {@code "Resolved [" + LogFormatUtils.formatValue(ex, -1, true) + "]"},
 *       the exception's {@code toString()} with line breaks as {@code <EOL>}. The warn logger exists only when Spring
 *       Boot's {@code spring.mvc.log-resolved-exception} is on (as {@code spring-boot-devtools} sets it): then
 *       {@code WebMvcAutoConfiguration.EnableWebMvcConfiguration.extendHandlerExceptionResolvers} names it after each
 *       resolver's class, and the default resolvers of {@code WebMvcConfigurationSupport} are the three in
 *       {@link #RESOLVER_LOGGERS}. The same text goes at DEBUG to each resolver's own logger, of the same name. Kept:
 *       {@code Resolved [}, the class name that follows (as in (e), here followed by {@code :} or {@code ]}), then
 *       {@code " [message withheld]]"}.
 *   <li><b>(h) {@value #MODULITH_INTERCEPTOR}</b> (correction 4), Spring Modulith 2.1.1,
 *       {@code CompletionRegisteringAdvisor.CompletionRegisteringMethodInterceptor.handleFailure}: when its DEBUG is
 *       off (always, under the floor) it writes at INFO through SLF4J
 *       {@code "Invocation of listener {} failed with message {}. Leaving event publication uncompleted."} with the
 *       listener's {@code Method} and {@code o_O.getMessage()} as arguments. The message is a string argument, so the
 *       appender cannot withhold it: for a failing alert, audit or roll-up listener it is the database's message. A
 *       text starting {@code Invocation of listener } and holding {@code " failed with message "} is cut after the
 *       first {@code failed with message}, and {@code " [message withheld]"} is added. What stays before it is the
 *       listener as {@link SafeText} renders a {@code Method}: its class and method name.
 *   <li><b>(i) ANY logger</b> (correction 4), Spring Framework 7.0.10: {@code ResponseEntityExceptionHandler
 *       .handleExceptionInternal} writes at WARN {@code "Response already committed. Ignoring: " + ex} and
 *       {@code DefaultHandlerExceptionResolver} (its {@code sendErrorResponse}, {@code handleHttpMessageNotReadable}
 *       and {@code handleHttpMessageNotWritable}) {@code "Ignoring exception, response committed already: " + ex},
 *       each on {@code LogFactory.getLog(getClass())}: for a class that extends Spring's, that is OUR class's name
 *       (the application's {@code shared.internal.ApiExceptionHandler}), so the row is keyed on the text, not on a
 *       logger. Kept: the prefix and the class name that follows it, as in (e) (followed by {@code :} or the end),
 *       then {@code " [message withheld]"}. The application's own code writes no line beginning with either prefix;
 *       a test over the main sources pins that.
 *   <li><b>(j) {@value #FLYWAY_SCRIPT_EXECUTOR}</b> (correction 4), Flyway 12.4.0,
 *       {@code DefaultSqlScriptExecutor.printWarnings}: a notice or warning the database raised while a migration ran,
 *       {@code LOG.info("DB: " + warning.getMessage())} for SQL state {@code 00000}, otherwise
 *       {@code LOG.warn("DB: " + warning.getMessage() + " (SQL State: " + warning.getState() + " - Error Code: " +
 *       warning.getCode() + ")")}. A text starting {@code DB: } becomes {@value #FLYWAY_DB_WITHHELD}, keeping a
 *       trailing {@code " (SQL State: <up to five of 0-9A-Z> - Error Code: <integer>)"} when it has exactly that form
 *       (the integer as in (a)).
 *   <li><b>(k) {@value #BOOT_TOMCAT_INITIALIZERS}</b> (correction 4), Spring Boot 4.1.2 ({@code spring-boot-tomcat};
 *       the name confirmed from the sources jar: the class is {@code DeferredServletContainerInitializers} in
 *       {@code org.springframework.boot.tomcat.servlet}, logger {@code LogFactory.getLog(
 *       DeferredServletContainerInitializers.class)}): {@code onStartup} writes at ERROR
 *       {@code "Error starting Tomcat context. Exception: " + ex.getClass().getName() + ". Message: " +
 *       ex.getMessage()}. Kept: the prefix and the class name up to the first {@code ". Message: "} (only when that
 *       part is a qualified class name, {@link #CLASS_NAME}), then
 *       {@code ". Message: [message withheld]"}. Without that shape, the prefix and {@code [message withheld]}.
 *   <li><b>(l) {@value #TOMCAT_COOKIE_PARSER}</b> (correction 4), Tomcat 11.0.27, {@code Cookie.logInvalidHeader}:
 *       {@code sm.getString("cookie.invalidCookieValue", headerValue)}, {@code "A cookie header was received [{0}]
 *       that contained an invalid cookie. That cookie will be ignored."}, where {@code {0}} is the header from the
 *       invalid cookie's name to the next {@code ;} (or the end), and at INFO with {@code cookie.fallToDebug} added.
 *       {@code UserDataHelper} (mode {@code INFO_THEN_DEBUG} by default) writes it at INFO the first time and again
 *       after each suppression interval (one day, unless the system property
 *       {@code org.apache.juli.logging.UserDataHelper.SUPPRESSION_TIME} says otherwise), at DEBUG in between. No
 *       exception is involved. EVERY text on this logger becomes {@value #COOKIE_WITHHELD}: a cookie's value can itself
 *       hold {@code ]}, so no part of the text is kept and no boundary is searched for. The application sets no
 *       cookie today; stage 3 introduces a session cookie, which must never be in a log.
 * </ul>
 *
 * <h2>Lines left on purpose, from the sweep (correction 4)</h2>
 *
 * <p>Found by the sweep of 11 Dec 2026 over the packaged class path, each with the reason it is left (taken from
 * Amendment 13, correction 4, and the evidence folder; this step did not read each of them again). Each is a judgement
 * that its path carries no record data; a line moves into the table when that judgement stops being true.
 *
 * <ul>
 *   <li>Spring MVC's {@code org.springframework.web.servlet.PageNotFound} lines ({@code Request method 'X' is not
 *       supported}, {@code No mapping for <method> <path>}) and Tomcat's {@code The host [...] is not valid},
 *       {@code Exception Processing [<request path>]} and its invalid response header line: text from the request,
 *       never from the database; the identifier scrubber applies.
 *   <li>The JSON-schema validator's {@code Failed to apply pattern} line: the pattern, the field's place and the
 *       regular-expression engine's message, which does not quote the value.
 *   <li>Hibernate Validator's message-template warnings: templates are constants of the code.
 *   <li>Tomcat's {@code Failed to load session} line: the in-memory session manager does not throw it.
 *   <li>Flyway's {@code Connection error: } and {@code Error while closing … Connection: } lines and Spring Boot's
 *       {@code Failed to bind Hikari metrics: }: connection texts, as HikariCP's own lines.
 *   <li>The shutdown lines of Spring's {@code DisposableBeanAdapter} and {@code InitDestroyAnnotationBeanPostProcessor}
 *       and Spring Security's {@code AutowireBeanFactoryObjectPostProcessor}: a bean's close failing (the pool and the
 *       entity manager factory closing), with no statement on a record.
 *   <li>Spring Boot's {@code Error handling failed (…)}.
 *   <li>The class-loading and resource-scanning warnings of Spring and Flyway.
 *   <li>Hibernate's bootstrap lines outside the classes first read.
 *   <li>PDFBox, FontBox and POI: font, file and formula errors on paths that read documents, which this application
 *       does not do with user files.
 *   <li>springdoc: off outside dev and test.
 * </ul>
 *
 * <p>Found by the sweep of 17 Dec 2026 over the jars Spring Boot 4.1.4 moves (plan Amendment 24, change (d);
 * {@code .reviews/evidence/boot-4.1.4/sweep/README.md}), each read in full, with the reason it is left:
 *
 * <ul>
 *   <li>Spring Framework 7.0.12's {@code HttpWebHandlerAdapter} (spring-web, line 371): its ERROR line with the
 *       exception concatenated into the text, the same line as the 11 Dec sweep's at line 378 (only
 *       {@code formatRequest(request)} became {@code formatRequest(request, false)}). WebFlux only: the application
 *       runs the servlet stack, and WebFlux is not on its path.
 *   <li>Log4j API 2.25.6, {@code LogManager}'s ten WARN lines {@code "{} Using SimpleLogger"} with an exception's
 *       message, and {@code SerializationUtil}'s WARN lines (line 154, {@code "Ignoring {} during deserialization"}
 *       with an exception's message; and {@code wrapObject}'s {@code "Unable to serialize an object of type {}, using
 *       a fallback value."}, new in 2.25.6, found by the corrected search of step F.1). {@code LogManager}'s lines
 *       run only when no Log4j provider is found, and {@code log4j-to-slf4j} is the provider here;
 *       {@code SerializationUtil} serialises and reads back serialised Log4j messages, which the application never
 *       does. All of them are written to Log4j's own {@code StatusLogger}, not to logback, so this table would not
 *       apply to them anyway; its fallback listener prints only ERROR and above, to standard error, unless
 *       {@code log4j2.statusLoggerLevel} is set, which the application does not do.
 * </ul>
 *
 * <h2>Known and left as they are, with the reason</h2>
 *
 * <ul>
 *   <li>HikariCP 7.0.2, {@code PoolBase} and {@code HikariPool}: lines that carry {@code e.getMessage()} as a string
 *       argument. {@code "{} - Failed to validate connection {} ({}). Possibly consider using a shorter maxLifetime
 *       value."} (WARN), {@code "{} - Failed to execute{} connection test query ({})."} (ERROR),
 *       {@code "{} - Default transaction isolation level detection failed ({})."} (WARN),
 *       {@code "{} - Failed to set query timeout for statement. ({})"},
 *       {@code "{} - Driver does not support get/set network timeout for connections. ({})"} and
 *       {@code "{} - Failed to set login timeout for data source. ({})"} (INFO), {@code "beginRequest Failed for: {},
 *       ({})"} and {@code "endRequest Failed for: {},({})"} (WARN). They say why the pool cannot give out a
 *       connection, and no statement carrying a record's data runs on those paths. The identifier scrubber applies to
 *       them like to every line. (A failed connect is written with its message as an argument only at DEBUG,
 *       {@code "{} - Failed to create/setup connection ({}): {}"}, which the floor refuses; its WARN line
 *       {@code "{} - Pool is empty, failed to create/setup connection ({})"} attaches the throwable, which the appender
 *       redacts.)
 *   <li>Hibernate ORM 7.4.13.Final, {@code CoreMessageLogger} (logger {@code org.hibernate.orm.core}) and
 *       {@code CollectionLogger}: lines that print an entity id, a collection's role and key (the collection's info
 *       string in {@code HHH90030002}, {@code HHH90030004}, {@code HHH90030005}, {@code HHH90030007} and
 *       {@code HHH90030008}), or an {@code AssertionFailure} ({@code HHH000099} at ERROR,
 *       {@code "an assertion failure occurred (...): %s"} with the throwable's {@code toString()}). Ids here are
 *       random UUIDs, which this project does not treat as patient identifiers. ({@code HHH000091},
 *       {@code "Expected type: %s, actual value: %s"}, prints the value's CLASS name, from {@code SetterMethodImpl}.)
 *   <li>Flyway 12.4.0, {@code DbMigrate.applyMigrations}: the ERROR line {@code "Migration of " + <version and
 *       description> + " failed! Changes successfully rolled back."} (or {@code "... failed! Please restore backups and
 *       roll back database and code!"}), whose text is fixed apart from the migration's version and description.
 *   <li>Tomcat 11.0.30, {@code Request.parseLocales} (logger {@code org.apache.catalina.connector.Request}, plan
 *       Amendment 24, change (c)): the INFO line {@code "More than the maximum allowed number of locales, [10], were
 *       detected. Use the maxLocaleCount attribute of the connector to resolve this if the application should accept
 *       more locales."} ({@code coyoteRequest.tooManyLocales}), written once for a request whose
 *       {@code Accept-Language} lists more than ten locales; the first ten are kept and the request goes on (11.0.27
 *       threw an {@code IllegalArgumentException} with the same text instead). The text is fixed apart from the
 *       number, and holds no request value. Spring Boot's request-context filter reads the locale on every request,
 *       before the security chain, and the line is not rate-limited ({@code UserDataHelper} is not used), so any
 *       client can cause one such line per request ({@code .reviews/evidence/boot-4.1.4/reread.md}, section 8).
 * </ul>
 *
 * <p>Plain class with no Spring dependency: it runs inside logback's appender, before any application context exists.
 */
final class LogTextRules {

    /** What replaces a database's message on rows (a) and (b). */
    static final String DATABASE_MESSAGE_WITHHELD = "[database message withheld]";

    /** Row (a): Hibernate's logger of SQL errors. */
    static final String HIBERNATE_JDBC_ERROR = "org.hibernate.orm.jdbc.error";

    /** Row (b): Hibernate's logger of SQL warnings. */
    static final String HIBERNATE_JDBC_WARN = "org.hibernate.orm.jdbc.warn";

    /** Rows (a) and (b): the code line, the only text kept on those two loggers. */
    static final Pattern CODE_LINE =
            Pattern.compile("HHH000247: ErrorCode: (?:0|[1-9][0-9]{0,9}), SQLState: (?:null|[0-9A-Z]{0,5})");

    /** Row (c): Hibernate's JDBC logger. */
    static final String HIBERNATE_JDBC = "org.hibernate.orm.jdbc";

    /** Row (c): the message id. */
    static final String METADATA_ID = "HHH100045:";

    /** Row (c): what is kept of a text that starts with the id. */
    static final String METADATA_KEPT = "HHH100045: Could not obtain connection metadata";

    /** Row (d): the start of every Tomcat container logger's name. */
    static final String TOMCAT_CONTAINER_LOGGERS = "org.apache.catalina.core.ContainerBase.";

    /** Row (d): the start of the text. */
    static final String SERVLET_SERVICE = "Servlet.service() for servlet [";

    /** Row (d): where the exception's message begins. */
    static final String THREW_EXCEPTION = "threw exception [";

    /** Row (e): Spring's loggers. */
    static final String SPRING_LOGGERS = "org.springframework.";

    /** Row (e): the start of the refresh failure line. */
    static final String REFRESH_FAILED =
            "Exception encountered during context initialization - cancelling refresh attempt: ";

    /** Row (f): Spring's JPA loggers. */
    static final String SPRING_JPA_LOGGERS = "org.springframework.orm.jpa.";

    /** Row (f): the start of the JPA failure line. */
    static final String JPA_FAILED = "Failed to initialize JPA EntityManagerFactory: ";

    /** Row (g): the three resolvers' loggers, each named after its class. */
    static final Set<String> RESOLVER_LOGGERS = Set.of(
            "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
            "org.springframework.web.servlet.mvc.annotation.ResponseStatusExceptionResolver",
            "org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver");

    /** Row (g): the start of the text. */
    static final String RESOLVED = "Resolved [";

    /** Row (d), correction 4: Spring's English bracket, in any locale's wording of Tomcat's line. */
    static final String REQUEST_PROCESSING_FAILED = "[Request processing failed";

    /** Row (h): Spring Modulith's interceptor of event listeners (a nested class, hence the {@code $}). */
    static final String MODULITH_INTERCEPTOR = "org.springframework.modulith.events.support"
            + ".CompletionRegisteringAdvisor$CompletionRegisteringMethodInterceptor";

    /** Row (h): the start of the text. */
    static final String INVOCATION_OF_LISTENER = "Invocation of listener ";

    /** Row (h): where the message begins; the text is cut after {@code failed with message}. */
    static final String FAILED_WITH_MESSAGE = " failed with message ";

    /** Row (i): {@code ResponseEntityExceptionHandler}'s prefix. */
    static final String RESPONSE_ALREADY_COMMITTED = "Response already committed. Ignoring: ";

    /** Row (i): {@code DefaultHandlerExceptionResolver}'s prefix. */
    static final String RESPONSE_COMMITTED_ALREADY = "Ignoring exception, response committed already: ";

    /** Row (j): Flyway's script executor. */
    static final String FLYWAY_SCRIPT_EXECUTOR = "org.flywaydb.core.internal.sqlscript.DefaultSqlScriptExecutor";

    /** Row (j): the start of the text. */
    static final String FLYWAY_DB = "DB: ";

    /** Row (j): what replaces the database's text. */
    static final String FLYWAY_DB_WITHHELD = FLYWAY_DB + DATABASE_MESSAGE_WITHHELD;

    /** Row (j): the trailing state and code that are kept, in exactly this form. */
    static final Pattern FLYWAY_STATE_AND_CODE =
            Pattern.compile(" \\(SQL State: [0-9A-Z]{0,5} - Error Code: (?:0|[1-9][0-9]{0,9})\\)\\z");

    /** Row (k): Spring Boot's Tomcat initialiser tracker (confirmed from {@code spring-boot-tomcat} 4.1.2). */
    static final String BOOT_TOMCAT_INITIALIZERS =
            "org.springframework.boot.tomcat.servlet.DeferredServletContainerInitializers";

    /** Row (k): the start of the text. */
    static final String TOMCAT_CONTEXT_FAILED = "Error starting Tomcat context. Exception: ";

    /** Row (k): where the message begins. */
    static final String DOT_MESSAGE = ". Message: ";

    /** Row (l): Tomcat's cookie parser. */
    static final String TOMCAT_COOKIE_PARSER = "org.apache.tomcat.util.http.parser.Cookie";

    /** Row (l): what replaces every text on that logger. */
    static final String COOKIE_WITHHELD = "[invalid cookie header: content withheld]";

    /**
     * Rows (e), (g), (i) and (k): a class name, which must be QUALIFIED (at least one dot), each segment a Java
     * identifier. A tightening of the approved wording ("letters, digits, {@code .}, {@code $}, {@code _}"), from the
     * early privacy read of M2.6c: a single word ({@code Smith: …}), a token starting with a digit and a name ending in
     * a dot are not class names, and such a text keeps only its prefix and {@code [message withheld]}.
     */
    static final Pattern CLASS_NAME = Pattern.compile("(?:[A-Za-z_$][A-Za-z0-9_$]*\\.)+[A-Za-z_$][A-Za-z0-9_$]*");

    private static final String WITHHELD = RedactedThrowableProxy.MESSAGE_WITHHELD;

    private LogTextRules() {}

    /**
     * {@code text} as the row for {@code loggerName} leaves it; unchanged (the same object) if no row applies.
     * {@code loggerName} is the event's ORIGINAL logger name. Null in, null out. Never throws.
     *
     * <p>Order: the rows that replace EVERY text of their logger ((a), (b), (l)) first; then the rows keyed on a logger
     * and a text; then row (i), keyed on the text alone, for whatever no logger row changed.
     */
    static String apply(String loggerName, String text) {
        if (text == null) {
            return null;
        }
        if (loggerName != null) {
            // (a), (b): only the code line is kept.
            if (loggerName.equals(HIBERNATE_JDBC_ERROR) || loggerName.equals(HIBERNATE_JDBC_WARN)) {
                return CODE_LINE.matcher(text).matches() ? text : DATABASE_MESSAGE_WITHHELD;
            }
            // (l): nothing of the text at all.
            if (loggerName.equals(TOMCAT_COOKIE_PARSER)) {
                return COOKIE_WITHHELD;
            }
            String byLogger = byLogger(loggerName, text);
            if (byLogger != null) {
                return byLogger;
            }
        }
        // (i): on any logger.
        for (String prefix : new String[] {RESPONSE_ALREADY_COMMITTED, RESPONSE_COMMITTED_ALREADY}) {
            if (text.startsWith(prefix)) {
                return withClassName(prefix, className(text, prefix.length(), false));
            }
        }
        return text;
    }

    /** The rows keyed on a logger and a text, other than (a), (b) and (l); null when none applies. */
    private static String byLogger(String loggerName, String text) {
        // (c): cut after the fixed words.
        if (loggerName.equals(HIBERNATE_JDBC) && text.startsWith(METADATA_ID)) {
            return text.startsWith(METADATA_KEPT) ? METADATA_KEPT : METADATA_ID + " " + WITHHELD;
        }
        // (d): cut after the first "threw exception" (English wording), or at Spring's English bracket (any wording);
        // the earlier cut wins.
        if (loggerName.startsWith(TOMCAT_CONTAINER_LOGGERS)) {
            int cut = -1;
            if (text.startsWith(SERVLET_SERVICE)) {
                int threw = text.indexOf(THREW_EXCEPTION);
                if (threw >= 0) {
                    cut = threw + THREW_EXCEPTION.length() - 1; // at the bracket after "threw exception "
                }
            }
            int bracket = text.indexOf(REQUEST_PROCESSING_FAILED);
            if (bracket >= 0 && (cut < 0 || bracket < cut)) {
                cut = bracket;
            }
            // Never through a value: the cut moves back to the start of a run of either shape that crosses it.
            return cut < 0 ? null : text.substring(0, IdentifierScrubber.safeCut(text, cut)) + WITHHELD;
        }
        // (f), checked before (e): both are Spring loggers, and no text starts with both prefixes.
        if (loggerName.startsWith(SPRING_JPA_LOGGERS) && text.startsWith(JPA_FAILED)) {
            return JPA_FAILED + WITHHELD;
        }
        // (e): the prefix and the class name.
        if (loggerName.startsWith(SPRING_LOGGERS) && text.startsWith(REFRESH_FAILED)) {
            return withClassName(REFRESH_FAILED, className(text, REFRESH_FAILED.length(), false));
        }
        // (g): "Resolved [", the class name, the fixed text, "]".
        if (RESOLVER_LOGGERS.contains(loggerName) && text.startsWith(RESOLVED)) {
            return withClassName(RESOLVED, className(text, RESOLVED.length(), true)) + "]";
        }
        // (h): cut after the first "failed with message".
        if (loggerName.equals(MODULITH_INTERCEPTOR) && text.startsWith(INVOCATION_OF_LISTENER)) {
            int failed = text.indexOf(FAILED_WITH_MESSAGE);
            if (failed >= 0) {
                int cut = failed + FAILED_WITH_MESSAGE.length() - 1;
                return text.substring(0, IdentifierScrubber.safeCut(text, cut)) + " " + WITHHELD;
            }
            return null;
        }
        // (j): the database's text withheld, its state and code kept when they have exactly the stated form.
        if (loggerName.equals(FLYWAY_SCRIPT_EXECUTOR) && text.startsWith(FLYWAY_DB)) {
            Matcher stateAndCode = FLYWAY_STATE_AND_CODE.matcher(text);
            return stateAndCode.find(FLYWAY_DB.length())
                    ? FLYWAY_DB_WITHHELD + stateAndCode.group()
                    : FLYWAY_DB_WITHHELD;
        }
        // (k): the class name, then the message withheld.
        if (loggerName.equals(BOOT_TOMCAT_INITIALIZERS) && text.startsWith(TOMCAT_CONTEXT_FAILED)) {
            int message = text.indexOf(DOT_MESSAGE, TOMCAT_CONTEXT_FAILED.length());
            if (message > TOMCAT_CONTEXT_FAILED.length()) {
                String className = text.substring(TOMCAT_CONTEXT_FAILED.length(), message);
                if (CLASS_NAME.matcher(className).matches()) {
                    return TOMCAT_CONTEXT_FAILED + className + DOT_MESSAGE + WITHHELD;
                }
            }
            return TOMCAT_CONTEXT_FAILED + WITHHELD;
        }
        return null;
    }

    /** {@code prefix}, the class name and a space if there is one, then {@code [message withheld]}. */
    private static String withClassName(String prefix, String className) {
        return prefix + (className.isEmpty() ? "" : className + " ") + WITHHELD;
    }

    /**
     * The class name at {@code start} of {@code text}: the run of {@link #CLASS_NAME} characters there, if it is
     * followed by {@code :}, by the end of the text, or (when {@code bracketEnds}) by {@code ]}; otherwise empty.
     */
    private static String className(String text, int start, boolean bracketEnds) {
        Matcher matcher = CLASS_NAME.matcher(text);
        matcher.region(start, text.length());
        if (!matcher.lookingAt()) {
            return "";
        }
        int end = matcher.end();
        if (end == text.length()) {
            return matcher.group();
        }
        char next = text.charAt(end);
        return next == ':' || (bracketEnds && next == ']') ? matcher.group() : "";
    }
}
