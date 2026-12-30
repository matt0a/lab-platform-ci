package gy.gov.moh.nphrl.labplatform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.properties.CanBeAnnotated;
import com.tngtech.archunit.core.domain.properties.HasAnnotations;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import gy.gov.moh.nphrl.labplatform.identity.internal.ExemptBuilderViolationFixtures;
import gy.gov.moh.nphrl.labplatform.identity.internal.RequestAdmissionViolationFixtures;
import gy.gov.moh.nphrl.labplatform.identity.internal.SecurityChainViolationFixtures;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionCheckArchitectureFixtures;
import gy.gov.moh.nphrl.labplatform.identity.internal.UserPermissionsViolationFixtures;
import gy.gov.moh.nphrl.labplatform.results.ArchitectureViolationFixtures;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.transaction.annotation.Transactional;

/**
 * Architecture rules behind the execution scopes (plan §2.2), checked on the production classes with ArchUnit
 * (on the test classpath through Spring Modulith):
 *
 * <ul>
 *   <li>In the department-scoped modules, event listeners never use {@code @ApplicationModuleListener} and are
 *       never {@code @Transactional}: those open the transaction before the listener body can open the scope.
 *       Async listeners are {@code @Async @TransactionalEventListener} without a transaction, open a
 *       {@code DepartmentTaskScope} and call a separate {@code REQUIRES_NEW} handler.
 *   <li>{@code IdentityLookup} is the only class that reads {@code user_department_role} outside a scope; only
 *       {@code AccessContextBuilder} calls {@code IdentityLookup.loadGrants}, and only {@code AccessContextFilter}
 *       (the {@code UserScope} bootstrap) and {@code MeController} build user contexts with it (one builder for both
 *       paths, S3b.1), with one stated exception: {@code UserPermissionsAdapter}, which answers
 *       {@code UserPermissions.holds} for a user who need not be the caller (plan Amendment 27, K2; A27-U0) and opens no
 *       scope; only {@code AccessContextFilter} opens a {@code UserScope}. Only {@code UserGrants} makes a context
 *       from grants, and only the builder asks it to; only listed classes ask {@code UserPermissions} about another
 *       user (none in A27-U0); only {@code SecurityConfiguration} uses the request filter, and no class uses
 *       {@code MeController}, so the two older exemptions cannot be borrowed with a made-up principal.
 * </ul>
 *
 * <p>Each rule is also run against deliberately wrong test-only classes to prove it can fail.
 *
 * <p>Threat model: these rules guard against an accidental or review-evading shortcut in our own production code; code
 * that sets out to defeat them with reflection is outside what an architecture test can close, and is a code-review
 * matter.
 */
class ScopingArchitectureTest {

    private static final String[] SCOPED_MODULES = {
        "gy.gov.moh.nphrl.labplatform.config..",
        "gy.gov.moh.nphrl.labplatform.accessioning..",
        "gy.gov.moh.nphrl.labplatform.results..",
        "gy.gov.moh.nphrl.labplatform.qc..",
        "gy.gov.moh.nphrl.labplatform.analytics..",
        "gy.gov.moh.nphrl.labplatform.exports..",
        "gy.gov.moh.nphrl.labplatform.alerts.."
    };

    private static final String IDENTITY_LOOKUP = "gy.gov.moh.nphrl.labplatform.identity.internal.IdentityLookup";
    private static final String ALERT_RECIPIENT_LOOKUP =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AlertRecipientLookup";
    private static final String ACCESS_CONTEXT_FILTER =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextFilter";
    private static final String ME_CONTROLLER = "gy.gov.moh.nphrl.labplatform.identity.internal.MeController";
    private static final String SECURITY_CONFIGURATION =
            "gy.gov.moh.nphrl.labplatform.identity.internal.SecurityConfiguration";
    private static final String GRANTS_CONVERTER =
            "gy.gov.moh.nphrl.labplatform.identity.internal.GrantsJwtAuthenticationConverter";
    private static final String SECURITY_FILTER_CHAIN = "org.springframework.security.web.SecurityFilterChain";
    private static final String FILTER_CHAIN_PROXY = "org.springframework.security.web.FilterChainProxy";
    private static final String DELEGATING_FILTER_PROXY = "org.springframework.web.filter.DelegatingFilterProxy";
    private static final String FILTER_REGISTRATION =
            "org.springframework.boot.web.servlet.AbstractFilterRegistrationBean";
    private static final String SECURITY_CONTEXT_PACKAGE = "org.springframework.security.core.context";
    private static final String AUTHENTICATION = "org.springframework.security.core.Authentication";
    private static final String CONSTRUCTOR = "<init>";
    private static final String SPRING_SECURITY = "org.springframework.security";
    private static final String PRE_AUTHORIZE = "org.springframework.security.access.prepost.PreAuthorize";

    /** A Spring Security type's name as class files hold it (slashes; a nested type with {@code $}). */
    private static final Pattern SECURITY_NAME_IN_BYTECODE =
            Pattern.compile("org/springframework/security/[A-Za-z0-9_/$]*[A-Za-z0-9_]");
    /** The one stated exception to the rule on building user contexts (plan Amendment 27, K2). */
    private static final String USER_PERMISSIONS_ADAPTER =
            "gy.gov.moh.nphrl.labplatform.identity.internal.UserPermissionsAdapter";

    private static final String USER_PERMISSIONS = "gy.gov.moh.nphrl.labplatform.identity.UserPermissions";
    private static final String USER_GRANTS = "gy.gov.moh.nphrl.labplatform.identity.internal.UserGrants";
    private static final String ACCESS_CONTEXT = "gy.gov.moh.nphrl.labplatform.identity.AccessContext";

    private static final String ACCESS_CONTEXT_BUILDER =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder";
    private static final String HOLDER = "gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder";
    private static final String GRANT_ENTITY = "gy.gov.moh.nphrl.labplatform.identity.internal.UserDepartmentRole";
    private static final String GRANT_REPOSITORY =
            "gy.gov.moh.nphrl.labplatform.identity.internal.UserDepartmentRoleRepository";
    private static final String DEV_USER_SEEDER = "gy.gov.moh.nphrl.labplatform.identity.internal.DevUserSeeder";

    /** The password encoder's configuration, in the local identity mode only (main-application plan M3.9). */
    private static final String LOCAL_SIGN_IN_CONFIGURATION =
            "gy.gov.moh.nphrl.labplatform.identity.internal.LocalSignInConfiguration";

    /** The session repository: the only place a security context is loaded or offered for saving (M3.11). */
    private static final String SESSION_CONTEXT_REPOSITORY =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AppSecurityContextRepository";

    /** The forgery-protection token's repository and request handler (M3.12j). */
    private static final String CSRF_TOKEN_REPOSITORY =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AppCsrfTokenRepository";

    private static final String CSRF_TOKEN_REQUEST_HANDLER =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AppCsrfTokenRequestHandler";

    /** The firewall in front of every chain (M3-U5c, review round 3). */
    private static final String SECRET_HEADER_FIREWALL =
            "gy.gov.moh.nphrl.labplatform.identity.internal.SecretHeaderFirewall";

    /** Which requests need the forgery-protection token (M3.12). */
    private static final String SESSION_CSRF_RULE = "gy.gov.moh.nphrl.labplatform.identity.internal.SessionCsrfRule";

    /** The forgery-protection token's bootstrap (M3.12e). */
    private static final String CSRF_CONTROLLER = "gy.gov.moh.nphrl.labplatform.identity.internal.CsrfController";

    private static final String SESSION_AUTHENTICATION =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AppSessionAuthentication";

    private static final String REQUEST_AUTHENTICATION =
            "gy.gov.moh.nphrl.labplatform.identity.internal.AppRequestAuthentication";

    private static final String SESSION_ENDED = "gy.gov.moh.nphrl.labplatform.identity.internal.SessionEndedException";

    /** The session service's refusal to start a session (main-application plan M3.10, Amendment 23). */
    private static final String SESSION_START_REFUSED =
            "gy.gov.moh.nphrl.labplatform.identity.internal.SessionStartRefusedException";

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    private static final JavaClasses WRONG_LISTENERS = new ClassFileImporter()
            .importClasses(
                    ArchitectureViolationFixtures.ModuleListener.class,
                    ArchitectureViolationFixtures.TransactionalMethodListener.class,
                    ArchitectureViolationFixtures.TransactionalClassListener.class);

    static final ArchRule NO_APPLICATION_MODULE_LISTENER_IN_SCOPED_MODULES = noMethods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAnyPackage(SCOPED_MODULES)
            .should()
            .beMetaAnnotatedWith(ApplicationModuleListener.class)
            .because("@ApplicationModuleListener opens its transaction before the listener can open the scope");

    static final ArchRule NO_TRANSACTIONAL_LISTENERS_IN_SCOPED_MODULES = methods()
            .that()
            .areDeclaredInClassesThat()
            .resideInAnyPackage(SCOPED_MODULES)
            .and()
            .areMetaAnnotatedWith(EventListener.class)
            .should()
            .notBeMetaAnnotatedWith(Transactional.class)
            .andShould()
            .notBeMetaAnnotatedWith(jakarta.transaction.Transactional.class)
            .andShould()
            .beDeclaredInClassesThat(
                    DescribedPredicate.not(CanBeAnnotated.Predicates.metaAnnotatedWith(Transactional.class))
                            .and(DescribedPredicate.not(CanBeAnnotated.Predicates.metaAnnotatedWith(
                                    jakarta.transaction.Transactional.class))))
            .because("the listener must open the DepartmentTaskScope before any transaction starts; "
                    + "it calls a separate REQUIRES_NEW handler instead")
            .allowEmptyShould(true);

    @Test
    void scopedModulesHaveNoApplicationModuleListener() {
        NO_APPLICATION_MODULE_LISTENER_IN_SCOPED_MODULES.check(PRODUCTION);
    }

    @Test
    void scopedModulesHaveNoTransactionalEventListeners() {
        NO_TRANSACTIONAL_LISTENERS_IN_SCOPED_MODULES.check(PRODUCTION);
    }

    @Test
    void listenerRulesCatchTheWrongShapes() {
        assertThat(NO_APPLICATION_MODULE_LISTENER_IN_SCOPED_MODULES
                        .evaluate(WRONG_LISTENERS)
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("ModuleListener"));
        assertThat(NO_TRANSACTIONAL_LISTENERS_IN_SCOPED_MODULES
                        .evaluate(WRONG_LISTENERS)
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("TransactionalMethodListener"))
                .anyMatch(line -> line.contains("TransactionalClassListener"));
        assertThat(NO_TRANSACTIONAL_LISTENERS_IN_SCOPED_MODULES
                        .evaluate(new ClassFileImporter()
                                .importClasses(ArchitectureViolationFixtures.CorrectAsyncListener.class))
                        .hasViolation())
                .isFalse();
    }

    /**
     * An access (a call or a method reference) to {@code owner}'s method {@code name}, through {@code owner} or any of
     * its subtypes: javac writes the receiver's static type as the target owner, so a call of an inherited method
     * through a subclass names the subclass (code review of A27-U0, round 2, finding 2).
     */
    private static DescribedPredicate<JavaAccess<?>> accessTo(String owner, String name) {
        return DescribedPredicate.describe(
                owner + "." + name + " (or through a subtype)",
                access -> access.getTargetOwner().isAssignableTo(owner)
                        && access.getName().equals(name));
    }

    private static final DescribedPredicate<JavaAccess<?>> BUILDS_A_USER_CONTEXT =
            accessTo(ACCESS_CONTEXT_BUILDER, "forUser");

    /**
     * Who may build a user's context through the one builder: the request filter, {@code /me}, and the one stated
     * exception, {@code UserPermissionsAdapter} (plan Amendment 27, K2). Calls and method references alike (code
     * review of A27-U0, round 1, finding 2): {@code accessTargetWhere} sees every access.
     */
    static final ArchRule BUILDS_USER_CONTEXTS = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(ACCESS_CONTEXT_FILTER)
            .and()
            .doNotHaveFullyQualifiedName(ME_CONTROLLER)
            .and()
            .doNotHaveFullyQualifiedName(USER_PERMISSIONS_ADAPTER)
            .should()
            .accessTargetWhere(BUILDS_A_USER_CONTEXT);

    /**
     * Below the builder, the context is made from grants by {@code UserGrants.toAccessContext}, which only the builder
     * calls, and that by {@code AccessContext.forUser}, which only {@code UserGrants} calls (code review of A27-U0,
     * round 1, finding 2): no class builds another user's context around the one builder. Read in the code on
     * 18 Dec 2026: these are today's only production callers.
     */
    static final ArchRule MAKES_A_CONTEXT_FROM_GRANTS = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(USER_GRANTS)
            .should()
            .accessTargetWhere(accessTo(ACCESS_CONTEXT, "forUser"));

    static final ArchRule TURNS_GRANTS_INTO_A_CONTEXT = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(ACCESS_CONTEXT_BUILDER)
            .should()
            .accessTargetWhere(accessTo(USER_GRANTS, "toAccessContext"));

    /**
     * Only the builder loads grants (S3b.1); calls and method references alike, through {@code IdentityLookup} or a
     * subclass (round 2, a neighbour of finding 2: this rule saw direct calls on the exact owner only).
     */
    static final ArchRule LOADS_GRANTS = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(ACCESS_CONTEXT_BUILDER)
            .should()
            .accessTargetWhere(accessTo(IDENTITY_LOOKUP, "loadGrants"));

    /**
     * The classes below the one builder are closed (round 2, finding 2 and its neighbours): the builder,
     * {@code AccessContext} and {@code UserGrants} cannot be extended (a final class or a record) and implement no
     * interface, so every access to their methods names them, and no call reaches them through a subclass or an
     * interface type; the adapter is final and implements {@code UserPermissions} alone. {@code IdentityLookup} is not
     * closed, because a test extends it; {@code accessTo} counts its subclasses instead. None of these classes is
     * proxied: Spring Modulith's observability wraps only a module's exposed types, controllers and listeners, and none
     * is {@code @Transactional}.
     */
    @Test
    void theClassesBelowTheOneBuilderAreClosed() {
        for (String closed : List.of(ACCESS_CONTEXT_BUILDER, ACCESS_CONTEXT, USER_GRANTS, USER_PERMISSIONS_ADAPTER)) {
            assertThat(PRODUCTION.get(closed).getModifiers()).as(closed).contains(JavaModifier.FINAL);
        }
        for (String closed : List.of(ACCESS_CONTEXT_BUILDER, ACCESS_CONTEXT, USER_GRANTS)) {
            assertThat(PRODUCTION.get(closed).getRawInterfaces()).as(closed).isEmpty();
        }
        assertThat(PRODUCTION.get(USER_PERMISSIONS_ADAPTER).getRawInterfaces())
                .extracting(JavaClass::getName)
                .containsExactly(USER_PERMISSIONS);
    }

    /**
     * {@code accessTo} sees a call of an inherited method through a subclass, which javac writes with the subclass as
     * its target owner (round 2, finding 2). Test-only classes stand in for a builder and its subclass, because the
     * real builder is final.
     */
    @Test
    void anInheritedCallThroughASubclassIsSeen() {
        JavaClasses planted = new ClassFileImporter()
                .importClasses(
                        ArchitectureViolationFixtures.ContextMaker.class,
                        ArchitectureViolationFixtures.ContextMakerSubclass.class,
                        ArchitectureViolationFixtures.RogueInheritedCall.class);
        DescribedPredicate<JavaAccess<?>> makes =
                accessTo(ArchitectureViolationFixtures.ContextMaker.class.getName(), "make");
        Set<JavaAccess<?>> accesses = planted.get(ArchitectureViolationFixtures.RogueInheritedCall.class)
                .getAccessesFromSelf();

        assertThat(accesses)
                .as("javac names the subclass as the target owner")
                .anyMatch(access -> access.getTargetOwner()
                                .getName()
                                .equals(ArchitectureViolationFixtures.ContextMakerSubclass.class.getName())
                        && access.getName().equals("make"));
        assertThat(accesses.stream().filter(makes::test)).hasSize(2);
    }

    /**
     * S3b.1 and plan Amendment 27, K2: the grants are loaded only by {@code AccessContextBuilder}, and user contexts are
     * built with it only by the request filter, {@code /me} and {@code UserPermissionsAdapter}, so every path computes
     * the same effective permissions; and nothing makes a context from grants around the builder.
     */
    @Test
    void onlyTheListedClassesBuildUserContextsThroughTheOneBuilder() {
        LOADS_GRANTS.check(PRODUCTION);
        BUILDS_USER_CONTEXTS.check(PRODUCTION);
        MAKES_A_CONTEXT_FROM_GRANTS.check(PRODUCTION);
        TURNS_GRANTS_INTO_A_CONTEXT.check(PRODUCTION);
        for (String caller : List.of(ACCESS_CONTEXT_FILTER, ME_CONTROLLER, USER_PERMISSIONS_ADAPTER)) {
            assertThat(PRODUCTION.get(caller).getAccessesFromSelf()).as(caller).anyMatch(BUILDS_A_USER_CONTEXT);
        }
        assertThat(PRODUCTION.get(ACCESS_CONTEXT_BUILDER).getMethodCallsFromSelf())
                .anyMatch(call -> call.getTarget().getOwner().getName().equals(IDENTITY_LOOKUP)
                        && call.getTarget().getName().equals("loadGrants"));
    }

    /**
     * Plan Amendment 27, K2: the user-context builders in the production classes are exactly the request filter,
     * {@code /me} and the adapter, counting calls and method references, so the adapter is the only addition; and each
     * rule still fails on its planted violations, test-only classes that are not on the list.
     */
    @Test
    void theUserPermissionsAdapterIsTheOnlyAdditionAndTheRulesStillFailOnPlantedBuilders() {
        Set<String> builders = new TreeSet<>();
        for (JavaClass javaClass : PRODUCTION) {
            if (javaClass.getAccessesFromSelf().stream().anyMatch(BUILDS_A_USER_CONTEXT)) {
                builders.add(javaClass.getName());
            }
        }
        assertThat(builders)
                .as(
                        "the classes that build user contexts; a new one is added only after review (plan Amendment 27, K2)")
                .containsExactlyInAnyOrder(ACCESS_CONTEXT_FILTER, ME_CONTROLLER, USER_PERMISSIONS_ADAPTER);

        JavaClasses planted = new ClassFileImporter()
                .importClasses(
                        ArchitectureViolationFixtures.RogueUserContext.class,
                        ArchitectureViolationFixtures.RogueUserContextByReference.class,
                        ArchitectureViolationFixtures.RogueContextFromGrants.class,
                        ArchitectureViolationFixtures.RogueGrantsToContext.class);
        assertThat(BUILDS_USER_CONTEXTS.evaluate(planted).getFailureReport().getDetails())
                .anyMatch(line -> line.contains("RogueUserContext.") || line.contains("RogueUserContext "))
                .anyMatch(line -> line.contains("RogueUserContextByReference"));
        assertThat(MAKES_A_CONTEXT_FROM_GRANTS
                        .evaluate(planted)
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("RogueContextFromGrants"));
        assertThat(TURNS_GRANTS_INTO_A_CONTEXT
                        .evaluate(planted)
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("RogueGrantsToContext"));
    }

    /**
     * Who may ask about another user's permissions (code review of A27-U0, round 1, finding 3; privacy review, note 1):
     * only the classes listed here may depend on {@code identity.UserPermissions} or anything assignable to it (the
     * adapter, a subinterface, another implementation; round 2, finding 1), besides the interface and its adapter.
     * Empty in A27-U0; stage 5 adds its accept and reverse jobs in their own steps, each after review.
     */
    static final List<String> USER_PERMISSIONS_CALLERS = List.of();

    static final ArchRule ASKS_ABOUT_ANOTHER_USER = noClasses()
            .that(DescribedPredicate.describe(
                    "are not the interface, its adapter or a listed caller",
                    (JavaClass javaClass) -> !javaClass.getName().equals(USER_PERMISSIONS)
                            && !javaClass.getName().equals(USER_PERMISSIONS_ADAPTER)
                            && !USER_PERMISSIONS_CALLERS.contains(javaClass.getName())))
            .should()
            .dependOnClassesThat()
            .areAssignableTo(USER_PERMISSIONS);

    /**
     * {@code UserPermissionsAdapter} is the one class implementing {@code UserPermissions} (round 2, a neighbour of
     * finding 1): no second implementing class, no subinterface, and (the adapter being final) no subclass. ArchUnit
     * does not see a lambda or method-reference implementation (it reads neither an invokedynamic call site's
     * descriptor nor casts); {@link #onlyTheInterfaceTheAdapterAndListedCallersNameUserPermissionsInBytecode} does.
     */
    static final ArchRule ONE_IMPLEMENTATION = classes()
            .that()
            .areAssignableTo(USER_PERMISSIONS)
            .should()
            .haveFullyQualifiedName(USER_PERMISSIONS)
            .orShould()
            .haveFullyQualifiedName(USER_PERMISSIONS_ADAPTER);

    @Test
    void onlyListedClassesAskAboutAnotherUsersPermissions() {
        ASKS_ABOUT_ANOTHER_USER.check(PRODUCTION);
        assertThat(ASKS_ABOUT_ANOTHER_USER
                        .evaluate(new ClassFileImporter()
                                .importClasses(ArchitectureViolationFixtures.RogueUserPermissionsCaller.class))
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("RogueUserPermissionsCaller"));
    }

    /**
     * The caller list holds through the concrete adapter, a method reference, a subinterface, or a second implementing
     * class (round 2, finding 1); and the adapter is the one implementing class.
     */
    @Test
    void theCallerListHoldsForTheAdapterAReferenceASubinterfaceAndASecondImplementingClass() {
        ONE_IMPLEMENTATION.check(PRODUCTION);
        JavaClasses planted = new ClassFileImporter()
                .importClasses(
                        UserPermissionsViolationFixtures.RogueAdapterCaller.class,
                        UserPermissionsViolationFixtures.RogueHoldsByReference.class,
                        UserPermissionsViolationFixtures.RogueWiderPermissions.class,
                        UserPermissionsViolationFixtures.RogueWiderPermissionsCaller.class,
                        UserPermissionsViolationFixtures.RogueSecondImplementation.class);

        List<String> asks =
                ASKS_ABOUT_ANOTHER_USER.evaluate(planted).getFailureReport().getDetails();
        for (String rogue : List.of(
                "$RogueAdapterCaller",
                "$RogueHoldsByReference",
                "$RogueWiderPermissions>",
                "$RogueWiderPermissionsCaller",
                "$RogueSecondImplementation")) {
            assertThat(asks).as(rogue).anyMatch(line -> line.contains(rogue));
        }
        assertThat(ONE_IMPLEMENTATION.evaluate(planted).getFailureReport().getDetails())
                .anyMatch(line -> line.contains("$RogueSecondImplementation>"))
                .anyMatch(line -> line.contains("$RogueWiderPermissions>"));
    }

    /** {@code UserPermissions}' name as class files hold it. */
    private static final String USER_PERMISSIONS_IN_BYTECODE = USER_PERMISSIONS.replace('.', '/');

    /**
     * The bytecode backstop for the two rules above (code review of A27-U0, round 3, finding 2), as for the grant table
     * below: the production class files that hold {@code UserPermissions}' name are exactly the interface, the adapter
     * and the listed callers. A class file holds the name for any use, also those ArchUnit does not import: a lambda or
     * method-reference implementation (the invokedynamic descriptor), a cast, a generic signature, a local variable's
     * type in the debug tables. A test-only class holding a lambda implementation as an {@code Object} shows the scan
     * finds it.
     */
    @Test
    void onlyTheInterfaceTheAdapterAndListedCallersNameUserPermissionsInBytecode() throws IOException {
        Set<String> naming = new TreeSet<>();
        for (JavaClass javaClass : PRODUCTION) {
            if (bytecodeContains(javaClass, USER_PERMISSIONS_IN_BYTECODE)) {
                naming.add(javaClass.getName());
            }
        }
        Set<String> expected = new TreeSet<>(USER_PERMISSIONS_CALLERS);
        expected.add(USER_PERMISSIONS);
        expected.add(USER_PERMISSIONS_ADAPTER);

        assertThat(naming).isEqualTo(expected);
        assertThat(bytecodeContains(
                        new ClassFileImporter()
                                .importClasses(UserPermissionsViolationFixtures.RogueLambdaImplementation.class)
                                .get(UserPermissionsViolationFixtures.RogueLambdaImplementation.class),
                        USER_PERMISSIONS_IN_BYTECODE))
                .as("a lambda implementation held as an Object")
                .isTrue();
    }

    /**
     * Who may use the two older exempt builders (code review of A27-U0, round 3, finding 1). Their exemption from
     * {@link #BUILDS_USER_CONTEXTS} is safe only because the user id comes from the authenticated request; a sibling
     * class that ran the filter with an authentication it made up, or called {@code /me}'s method with a token it built,
     * would build another user's context through them. So only {@code SecurityConfiguration} (which puts the filter in
     * the chain) depends on {@code AccessContextFilter}, and no class but {@code MeController} and its own nested types
     * depends on {@code MeController}: a call, a method reference, a field or parameter, and a subclass alike.
     */
    static final ArchRule USES_THE_REQUEST_FILTER = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(SECURITY_CONFIGURATION)
            .and()
            .doNotHaveFullyQualifiedName(ACCESS_CONTEXT_FILTER)
            .should()
            .dependOnClassesThat()
            .areAssignableTo(ACCESS_CONTEXT_FILTER);

    static final ArchRule USES_ME_CONTROLLER = noClasses()
            .that(DescribedPredicate.describe(
                    "are not MeController or one of its nested types",
                    (JavaClass javaClass) -> !isOrIsNestedIn(javaClass, ME_CONTROLLER)))
            .should()
            .dependOnClassesThat()
            .areAssignableTo(ME_CONTROLLER);

    /**
     * Whether {@code javaClass} is {@code name} or nested in it, by ArchUnit's real enclosing classes (round 6: until
     * then this rule tested the name for a {@code ME_CONTROLLER + "$"} prefix, which a separate top-level class named
     * {@code MeController$Rogue} would have passed).
     */
    private static boolean isOrIsNestedIn(JavaClass javaClass, String name) {
        for (Optional<JavaClass> current = Optional.of(javaClass);
                current.isPresent();
                current = current.get().getEnclosingClass()) {
            if (current.get().getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    @Test
    void onlySecurityConfigurationUsesTheRequestFilter() {
        USES_THE_REQUEST_FILTER.check(PRODUCTION);
        assertThat(PRODUCTION.get(SECURITY_CONFIGURATION).getDirectDependenciesFromSelf())
                .as("the positive control: SecurityConfiguration puts the filter in the chain")
                .anyMatch(dependency -> dependency.getTargetClass().getName().equals(ACCESS_CONTEXT_FILTER));
        assertThat(USES_THE_REQUEST_FILTER
                        .evaluate(new ClassFileImporter()
                                .importClasses(ExemptBuilderViolationFixtures.RogueFilterUser.class))
                        .getFailureReport()
                        .getDetails())
                .anyMatch(line -> line.contains("$RogueFilterUser"));
    }

    /**
     * {@code MeController} stays a non-final class: Spring Modulith's observability (on by default) proxies controllers
     * through a CGLIB subclass, which a final class would refuse at startup. The rule counts inheritance instead.
     */
    @Test
    void noOtherClassCallsOrExtendsMeController() {
        USES_ME_CONTROLLER.check(PRODUCTION);
        List<String> details = USES_ME_CONTROLLER
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                ExemptBuilderViolationFixtures.RogueMeCaller.class,
                                ExemptBuilderViolationFixtures.RogueMeSubclass.class))
                .getFailureReport()
                .getDetails();
        assertThat(details).as("a call with a made-up token").anyMatch(line -> line.contains("$RogueMeCaller"));
        assertThat(details).as("a subclass").anyMatch(line -> line.contains("$RogueMeSubclass"));
        assertThat(USES_ME_CONTROLLER
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.dollarNamedMeCaller()))
                        .getFailureReport()
                        .getDetails())
                .as("a separate top-level class named MeController$Rogue (round 6)")
                .anyMatch(line -> line.contains("MeController$Rogue."));
    }

    /**
     * The ways to run the request filter without naming it, or to hand it a made-up principal (code review of A27-U0,
     * round 4; the full table with its reasons is in the unit's {@code deviations.md}):
     *
     * <ul>
     *   <li>Its instance from the chain ({@code SecurityFilterChain.getFilters}, {@code FilterChainProxy.getFilters},
     *       {@code getFilterChains}): {@link #DISCOVERS_FILTERS} (no production caller) and
     *       {@link #HOLDS_THE_SECURITY_CHAIN} (only {@code SecurityConfiguration} holds a chain, a proxy, a
     *       {@code DelegatingFilterProxy} or a filter registration).
     *   <li>As a bean, by a supertype ({@code Filter}, {@code OncePerRequestFilter}, a list, {@code getBeansOfType}):
     *       none exists; it is built with {@code new} inside the chain ({@code AccessContextFilterIT} pins it).
     *   <li>The whole chain run as a {@code Filter}: NOT safe in itself (corrected in round 5). An authentication put
     *       only into the holder is replaced before the request filter reads it, but a request that carries a saved
     *       context (for example from Spring's {@code SecurityContextHolderAwareRequestFilter} and its {@code login})
     *       is loaded by the chain and reaches the request filter ({@code AccessContextFilterIT} shows both). What
     *       closes it is that no unreviewed class can produce the saved context: {@link #USES_SPRING_SECURITY}.
     *   <li>A made-up authentication, the other half of every route: {@link #CHANGES_THE_SECURITY_CONTEXT} (only the
     *       filter touches the security context) and {@link #MAKES_AN_AUTHENTICATION} (only the filter and the
     *       converter make one).
     *   <li>Reflection or {@code getBean} by name with a cast to {@code Object}: a stated limit.
     * </ul>
     *
     * <p>These four rules are narrower cases of the deny-by-default rule {@link #USES_SPRING_SECURITY}, which is the
     * backstop; they stay because each says more exactly what went wrong.
     */
    static final ArchRule DISCOVERS_FILTERS = noClasses()
            .should()
            .accessTargetWhere(DescribedPredicate.describe(
                    "SecurityFilterChain.getFilters or FilterChainProxy.getFilters/getFilterChains (or a subtype's)",
                    (JavaAccess<?> access) -> (access.getName().equals("getFilters")
                                    && access.getTargetOwner().isAssignableTo(SECURITY_FILTER_CHAIN))
                            || (access.getName().equals("getFilters")
                                    && access.getTargetOwner().isAssignableTo(FILTER_CHAIN_PROXY))
                            || (access.getName().equals("getFilterChains")
                                    && access.getTargetOwner().isAssignableTo(FILTER_CHAIN_PROXY))));

    static final ArchRule HOLDS_THE_SECURITY_CHAIN = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(SECURITY_CONFIGURATION)
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are a security filter chain, its proxy, a DelegatingFilterProxy or a filter registration",
                    (JavaClass javaClass) -> javaClass.isAssignableTo(SECURITY_FILTER_CHAIN)
                            || javaClass.isAssignableTo(FILTER_CHAIN_PROXY)
                            || javaClass.isAssignableTo(DELEGATING_FILTER_PROXY)
                            || javaClass.isAssignableTo(FILTER_REGISTRATION)));

    /**
     * Only the request filter touches the security context, or runs code under a security context it chose. From M3.11
     * the session repository too: it is the one place a context is loaded (from an admitted session cookie) and the
     * one place a save is offered, and Spring's {@code SecurityContextRepository} contract hands it the context types
     * (section 5a (c), Amendment 23 (s)). It never sets the holder; only the filter does. Its deferred context is a
     * nested class ({@code DeferredSecurityContext} has two methods, so no lambda), admitted by the enclosing-class
     * chain as {@link #reviewedEntryOf} reads it, never by splitting the name at {@code $} (A27-U0, round 6).
     */
    static final ArchRule CHANGES_THE_SECURITY_CONTEXT = noClasses()
            .that(DescribedPredicate.describe(
                    "are neither the request filter nor the session repository (or a class nested in it)",
                    (JavaClass javaClass) -> !javaClass.getName().equals(ACCESS_CONTEXT_FILTER)
                            && !isOrIsNestedIn(javaClass, SESSION_CONTEXT_REPOSITORY)))
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are in org.springframework.security.core.context, .concurrent or .task",
                    (JavaClass javaClass) -> javaClass.getPackageName().equals(SECURITY_CONTEXT_PACKAGE)
                            || javaClass.getPackageName().startsWith("org.springframework.security.concurrent")
                            || javaClass.getPackageName().startsWith("org.springframework.security.task")));

    /**
     * Only the request filter and the converter make an authentication: a constructor of an {@code Authentication},
     * called or referenced, or the converter's {@code convert}. From M3.11 the session repository too, for exactly one
     * type: it builds an {@code AppSessionAuthentication} from a session {@code SessionService.admit} admitted (and the
     * filter builds the request's {@code AppRequestAuthentication}); and the two token classes themselves, whose only
     * such call is their own {@code super(...)} to {@code AbstractAuthenticationToken}.
     * {@link #theSessionClassesMakeOnlyTheirOwnAuthentications} pins exactly which constructors each of them calls.
     */
    static final ArchRule MAKES_AN_AUTHENTICATION = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(ACCESS_CONTEXT_FILTER)
            .and()
            .doNotHaveFullyQualifiedName(GRANTS_CONVERTER)
            .and()
            .doNotHaveFullyQualifiedName(SESSION_CONTEXT_REPOSITORY)
            .and()
            .doNotHaveFullyQualifiedName(SESSION_AUTHENTICATION)
            .and()
            .doNotHaveFullyQualifiedName(REQUEST_AUTHENTICATION)
            .should()
            .accessTargetWhere(DescribedPredicate.describe(
                    "a constructor of an Authentication, or GrantsJwtAuthenticationConverter.convert",
                    (JavaAccess<?> access) -> (access.getName().equals(CONSTRUCTOR)
                                    && access.getTargetOwner().isAssignableTo(AUTHENTICATION))
                            || (access.getName().equals("convert")
                                    && access.getTargetOwner().isAssignableTo(GRANTS_CONVERTER))));

    @Test
    void noClassTakesTheRequestFilterFromTheSecurityChain() {
        DISCOVERS_FILTERS.check(PRODUCTION);
        HOLDS_THE_SECURITY_CHAIN.check(PRODUCTION);
        assertThat(PRODUCTION.get(SECURITY_CONFIGURATION).getDirectDependenciesFromSelf())
                .as("the positive control: SecurityConfiguration builds the chains")
                .anyMatch(dependency -> dependency.getTargetClass().getName().equals(SECURITY_FILTER_CHAIN));
        JavaClasses planted = new ClassFileImporter()
                .importClasses(
                        SecurityChainViolationFixtures.RogueChainWalker.class,
                        SecurityChainViolationFixtures.RogueChainWalkerByReference.class,
                        SecurityChainViolationFixtures.RogueProxyWalker.class,
                        SecurityChainViolationFixtures.RogueRegistrationUser.class);
        List<String> discovers =
                DISCOVERS_FILTERS.evaluate(planted).getFailureReport().getDetails();
        List<String> holds =
                HOLDS_THE_SECURITY_CHAIN.evaluate(planted).getFailureReport().getDetails();
        for (String rogue : List.of("$RogueChainWalker.", "$RogueChainWalkerByReference.", "$RogueProxyWalker.")) {
            assertThat(discovers).as("discovers: " + rogue).anyMatch(line -> line.contains(rogue));
        }
        for (String rogue : List.of(
                "$RogueChainWalker.",
                "$RogueChainWalkerByReference.",
                "$RogueProxyWalker.",
                "$RogueRegistrationUser.")) {
            assertThat(holds).as("holds: " + rogue).anyMatch(line -> line.contains(rogue));
        }
        // Round 5, suggestion 3: each remaining branch pinned on its own, so that removing one turns this test red.
        JavaClasses branches = new ClassFileImporter()
                .importClasses(
                        SecurityChainViolationFixtures.RogueConcreteChainWalker.class,
                        SecurityChainViolationFixtures.RogueProxyFilterLookup.class,
                        SecurityChainViolationFixtures.RogueDelegatingProxyHolder.class);
        List<String> discoversBranches =
                DISCOVERS_FILTERS.evaluate(branches).getFailureReport().getDetails();
        assertThat(discoversBranches)
                .as("discovers: a concrete chain's getFilters")
                .anyMatch(line -> line.contains("$RogueConcreteChainWalker."));
        assertThat(discoversBranches)
                .as("discovers: the proxy's getFilters(String)")
                .anyMatch(line -> line.contains("$RogueProxyFilterLookup."));
        assertThat(HOLDS_THE_SECURITY_CHAIN
                        .evaluate(branches)
                        .getFailureReport()
                        .getDetails())
                .as("holds: a DelegatingFilterProxy alone")
                .anyMatch(line -> line.contains("$RogueDelegatingProxyHolder."));
    }

    @Test
    void onlyTheRequestFilterChangesTheSecurityContext() {
        CHANGES_THE_SECURITY_CONTEXT.check(PRODUCTION);
        assertThat(PRODUCTION.get(ACCESS_CONTEXT_FILTER).getDirectDependenciesFromSelf())
                .as("the positive control: the filter sets the context")
                .anyMatch(dependency ->
                        dependency.getTargetClass().getPackageName().equals(SECURITY_CONTEXT_PACKAGE));
        List<String> details = CHANGES_THE_SECURITY_CONTEXT
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                SecurityChainViolationFixtures.RogueSecurityContext.class,
                                SecurityChainViolationFixtures.RogueStrategyUser.class))
                .getFailureReport()
                .getDetails();
        assertThat(details).anyMatch(line -> line.contains("$RogueSecurityContext."));
        assertThat(details).anyMatch(line -> line.contains("$RogueStrategyUser."));
    }

    @Test
    void onlyTheFilterAndTheConverterMakeAnAuthentication() {
        MAKES_AN_AUTHENTICATION.check(PRODUCTION);
        assertThat(PRODUCTION.get(GRANTS_CONVERTER).getAccessesFromSelf())
                .as("the positive control: the converter makes the token")
                .anyMatch(access -> access.getName().equals(CONSTRUCTOR)
                        && access.getTargetOwner().isAssignableTo(AUTHENTICATION));
        List<String> details = MAKES_AN_AUTHENTICATION
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                SecurityChainViolationFixtures.RogueAuthentication.class,
                                SecurityChainViolationFixtures.RogueAuthenticationByReference.class,
                                SecurityChainViolationFixtures.RogueConverterUser.class))
                .getFailureReport()
                .getDetails();
        assertThat(details).anyMatch(line -> line.contains("$RogueAuthentication."));
        assertThat(details).anyMatch(line -> line.contains("$RogueAuthenticationByReference."));
        assertThat(details).anyMatch(line -> line.contains("$RogueConverterUser."));
    }

    /**
     * Spring Security types any production class may use, each because it can neither produce nor store an
     * authentication (deny by default; code review of A27-U0, round 5). The list is exact: another type of the same
     * package is not harmless by default.
     */
    static final Map<String, String> HARMLESS_SECURITY_TYPES = Map.of(
            "org.springframework.security.access.AccessDeniedException",
            "an exception that refuses: it carries a message, holds no principal and writes nothing",
            "org.springframework.security.access.prepost.PreAuthorize",
            "an annotation that asks for a permission; only as hasAuthority('<PERMISSION>'), hasAnyAuthority of such names, or isAuthenticated(),"
                    + " pinned by preAuthorizeAsksOnlyForAPermission (SpEL could otherwise name any type)");

    /**
     * The production classes that may use any Spring Security type, each reviewed, by exact class name (a nested
     * class goes with its class); never a package, so the next class added to {@code identity.internal} is reviewed
     * too. Every class of stage M3 that touches Spring Security adds, in the same commit as the class, all three: its
     * entry here with its reason, a positive control that it uses what its entry says, and a planted unlisted class
     * doing the same that the rule must report.
     */
    static final Map<String, String> REVIEWED_SECURITY_USERS = Map.ofEntries(
            Map.entry(
                    ACCESS_CONTEXT_FILTER,
                    "the request filter: reads the authentication (a token, or from M3.11 an admitted session),"
                            + " builds the user's context, sets its authorities"),
            Map.entry(
                    SESSION_CONTEXT_REPOSITORY,
                    "the only SecurityContextRepository (M3.11, Amendment 23 (s)): loads an admitted session cookie"
                            + " into an AppSessionAuthentication, for the first time on a REQUEST dispatch only (M3-U5c, review"
                            + " round 2), stores nothing"),
            Map.entry(
                    CSRF_TOKEN_REPOSITORY,
                    "the forgery-protection token's repository (CsrfTokenRepository; M3.12j): loads through a wrapped"
                            + " CookieCsrfTokenRepository, saves only the cookie SessionCookies builds, and never"
                            + " saves a deferred token; in the API chain since M3.12"),
            Map.entry(
                    CSRF_TOKEN_REQUEST_HANDLER,
                    "reads the forgery-protection token from its header only (CsrfTokenRequestHandler; M3.12j), no"
                            + " form parameter and no masking; hands on only the expected value, so a refused one enters no"
                            + " exception's text (M3-U5c, review round 2); in the API chain since M3.12"),
            Map.entry(
                    SECRET_HEADER_FIREWALL,
                    "Spring's StrictHttpFirewall, asked first, for a header that can hold a secret, with Spring's own"
                            + " predicate and a fixed text, so a refused value enters no exception (M3-U5c, review round"
                            + " 3); every other check is Spring's"),
            Map.entry(
                    SESSION_CSRF_RULE,
                    "says which requests need the forgery-protection token (RequestMatcher; M3.12): every request that is"
                            + " not GET, HEAD or OPTIONS and carries the session cookie, and from M3.12k the local sign-in, the"
                            + " sign-out and the session activity endpoint without one, but the legacy login (C3)"),
            Map.entry(
                    CSRF_CONTROLLER,
                    "the public bootstrap of the forgery-protection token (CsrfToken; M3.12e): answers the browser's own"
                            + " token, or a new one with its cookie as a header of the declared answer; reads no"
                            + " authentication"),
            Map.entry(
                    SESSION_AUTHENTICATION,
                    "the session-admitted authentication (AbstractAuthenticationToken; M3.11): ids only, no"
                            + " credentials, details or authorities"),
            Map.entry(
                    REQUEST_AUTHENTICATION,
                    "the request's authentication with the permission authorities (AbstractAuthenticationToken; M3.11,"
                            + " Amendment 23 (g)); never stored"),
            Map.entry(
                    SESSION_ENDED,
                    "the 401 session-ended refusal of a session whose user is no longer active (an"
                            + " AuthenticationException, answered by the entry point; M3.11); a fixed message"),
            Map.entry(
                    "gy.gov.moh.nphrl.labplatform.identity.internal.AccessScopeConfiguration",
                    "switches method security on (@EnableMethodSecurity)"),
            Map.entry(
                    "gy.gov.moh.nphrl.labplatform.identity.internal.AccessTokenIssuer",
                    "signs the access token after a password check (JwtEncoder); token issuing is stage M3's"),
            Map.entry(DEV_USER_SEEDER, "hashes the dev users' password with the PasswordEncoder (dev, demo, ci only)"),
            Map.entry(GRANTS_CONVERTER, "turns the validated JWT into the authentication the request filter reads"),
            Map.entry(
                    LOCAL_SIGN_IN_CONFIGURATION,
                    "declares the BCrypt PasswordEncoder bean, in the local identity mode only (M3.9; moved from"
                            + " IdentityConfiguration, which no longer uses Spring Security)"),
            Map.entry(
                    "gy.gov.moh.nphrl.labplatform.identity.internal.LoginService",
                    "checks a password against its hash (PasswordEncoder)"),
            Map.entry(
                    ME_CONTROLLER,
                    "refuses a user no longer active with the token's InvalidBearerTokenException or the session's"
                            + " SessionEndedException (from M3.11 it reads the user from the access context, no longer"
                            + " the JWT)"),
            Map.entry(
                    "gy.gov.moh.nphrl.labplatform.identity.internal.ProblemDetailsAccessDeniedHandler",
                    "writes the fixed 403 body (AccessDeniedHandler)"),
            Map.entry(
                    "gy.gov.moh.nphrl.labplatform.identity.internal.ProblemDetailsAuthenticationEntryPoint",
                    "writes the fixed 401 body (AuthenticationEntryPoint); from M3.11 also the fixed session-ended"
                            + " body"),
            Map.entry(
                    SECURITY_CONFIGURATION,
                    "builds the security filter chains (from M3.11 with the session repository and logout off); its"
                            + " bearer token resolver (OAuth2AuthenticationException) refuses a request with both"
                            + " credentials through the one header check carriesBothCredentials, after the public check"
                            + " and before Spring's DefaultBearerTokenResolver (M3.12m); from M3.12 its API chain checks"
                            + " the CSRF token (the application's repository, handler and SessionCsrfRule, with a session"
                            + " strategy that does nothing); from M3.12e the CSRF bootstrap is one of its public"
                            + " requests, never admitted on a session cookie, a bearer token on it ignored"),
            Map.entry(
                    SESSION_START_REFUSED,
                    "the session service's refusal to start a session (an AuthenticationException, so the sign-in"
                            + " paths' failure handler answers it; M3.10, Amendment 23); a fixed message, no principal"),
            Map.entry(
                    "gy.gov.moh.nphrl.labplatform.identity.internal.TokenConfiguration",
                    "the JWT encoder and decoder beans and the token validators"));

    /** Whether {@code type} is a Spring Security type outside {@link #HARMLESS_SECURITY_TYPES}. */
    private static boolean isGuardedSecurityType(JavaClass type) {
        String packageName = type.getPackageName();
        return (packageName.equals(SPRING_SECURITY) || packageName.startsWith(SPRING_SECURITY + "."))
                && !HARMLESS_SECURITY_TYPES.containsKey(type.getName());
    }

    /**
     * ArchUnit's view of "belongs to a reviewed class": the reviewed entry that is this class or one of its real
     * enclosing classes, followed through {@code getEnclosingClass()} (code review of A27-U0, round 6: never by
     * splitting the name at {@code $}, which Java allows in a top-level name). ArchUnit 1.4.2 fills the enclosing class
     * from the candidate's own class file (read in its jar, {@code JavaClassProcessor}): for a member class from its
     * {@code InnerClasses} entry for itself, for a local or anonymous class from its {@code EnclosingMethod} attribute.
     * A lambda has no class of its own: its body is a synthetic method of the declaring class, so its dependencies are
     * that class's. A top-level class has neither attribute for itself, whatever its name.
     */
    private static Optional<String> reviewedEntryOf(JavaClass javaClass) {
        for (Optional<JavaClass> current = Optional.of(javaClass);
                current.isPresent();
                current = current.get().getEnclosingClass()) {
            if (REVIEWED_SECURITY_USERS.containsKey(current.get().getName())) {
                return Optional.of(current.get().getName());
            }
        }
        return Optional.empty();
    }

    /**
     * The class files' view of the same (round 6), read from the class files themselves: a class belongs to a reviewed
     * class only if it is that class or each step up its chain is agreed by both sides. The candidate's own
     * {@code InnerClasses} entry for itself (a member class) or its {@code EnclosingMethod} attribute (a local or
     * anonymous class) names its enclosing class, AND that class's own {@code InnerClasses} attribute lists the candidate.
     * So a class cannot merely claim to be nested. javac writes both sides; a forged class file is not something our
     * Java sources can produce, and is outside the threat model.
     */
    private static Optional<String> reviewedEntryInClassFiles(String binaryName) throws IOException {
        Optional<String> current = Optional.of(binaryName);
        for (int depth = 0; current.isPresent() && depth < 16; depth++) {
            if (REVIEWED_SECURITY_USERS.containsKey(current.get())) {
                return current;
            }
            current = agreedEnclosingClass(current.get());
        }
        return Optional.empty();
    }

    /** The enclosing class both class files agree on, or empty (a top-level class, or a claim the other side denies). */
    static Optional<String> agreedEnclosingClass(String binaryName) throws IOException {
        Optional<ClassFileNesting> candidate = ClassFileNesting.read(binaryName);
        if (candidate.isEmpty() || candidate.get().claimedEnclosing().isEmpty()) {
            return Optional.empty();
        }
        String claimed = candidate.get().claimedEnclosing().get();
        Optional<ClassFileNesting> enclosing = ClassFileNesting.read(claimed);
        if (enclosing.isEmpty()) {
            return Optional.empty();
        }
        String listedOuter = enclosing.get().innerClasses().get(binaryName);
        boolean agreed = listedOuter != null && (listedOuter.isEmpty() || listedOuter.equals(claimed));
        return agreed ? Optional.of(claimed) : Optional.empty();
    }

    /**
     * The nesting a class file states about itself: its own name, the enclosing class it claims (its
     * {@code InnerClasses} entry for itself with an outer class, else its {@code EnclosingMethod} class), and every
     * {@code InnerClasses} entry (inner class to its outer class, or to "" for a local or anonymous class). Read with
     * the class-file format only (JVMS 4.1, 4.4, 4.7.6, 4.7.7); names in binary form with dots.
     */
    record ClassFileNesting(String name, Optional<String> claimedEnclosing, Map<String, String> innerClasses) {

        static Optional<ClassFileNesting> read(String binaryName) throws IOException {
            InputStream raw = ScopingArchitectureTest.class
                    .getClassLoader()
                    .getResourceAsStream(binaryName.replace('.', '/') + ".class");
            if (raw == null) {
                return Optional.empty();
            }
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(raw))) {
                return Optional.of(parse(in));
            }
        }

        private static ClassFileNesting parse(DataInputStream in) throws IOException {
            in.readInt(); // magic
            in.readUnsignedShort(); // minor
            in.readUnsignedShort(); // major
            int count = in.readUnsignedShort();
            Object[] pool = new Object[count];
            for (int index = 1; index < count; index++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> pool[index] = in.readUTF(); // Utf8
                    case 7 -> pool[index] = in.readUnsignedShort(); // Class: index of its name
                    case 8, 16, 19, 20 -> in.readUnsignedShort(); // String, MethodType, Module, Package
                    case 3, 4, 9, 10, 11, 12, 17, 18 ->
                        in.readInt(); // Integer, Float, refs, NameAndType, (Invoke)Dynamic
                    case 5, 6 -> { // Long, Double: two slots
                        in.readLong();
                        index++;
                    }
                    case 15 -> { // MethodHandle
                        in.readUnsignedByte();
                        in.readUnsignedShort();
                    }
                    default -> throw new IOException("unknown constant pool tag " + tag);
                }
            }
            in.readUnsignedShort(); // access flags
            String name = className(pool, in.readUnsignedShort());
            in.readUnsignedShort(); // super class
            in.skipNBytes(2L * in.readUnsignedShort()); // interfaces
            for (int members = 0; members < 2; members++) { // fields, then methods
                int memberCount = in.readUnsignedShort();
                for (int member = 0; member < memberCount; member++) {
                    in.skipNBytes(6); // access, name, descriptor
                    skipAttributes(in);
                }
            }
            Map<String, String> innerClasses = new HashMap<>();
            String enclosingMethodClass = null;
            int attributes = in.readUnsignedShort();
            for (int attribute = 0; attribute < attributes; attribute++) {
                String attributeName = (String) pool[in.readUnsignedShort()];
                int length = in.readInt();
                if ("InnerClasses".equals(attributeName)) {
                    int entries = in.readUnsignedShort();
                    for (int entry = 0; entry < entries; entry++) {
                        String inner = className(pool, in.readUnsignedShort());
                        int outerIndex = in.readUnsignedShort();
                        in.readUnsignedShort(); // simple name
                        in.readUnsignedShort(); // flags
                        innerClasses.put(inner, outerIndex == 0 ? "" : className(pool, outerIndex));
                    }
                } else if ("EnclosingMethod".equals(attributeName)) {
                    enclosingMethodClass = className(pool, in.readUnsignedShort());
                    in.readUnsignedShort(); // method
                } else {
                    in.skipNBytes(length);
                }
            }
            String ownOuter = innerClasses.get(name);
            Optional<String> claimed = ownOuter != null && !ownOuter.isEmpty()
                    ? Optional.of(ownOuter)
                    : Optional.ofNullable(enclosingMethodClass);
            return new ClassFileNesting(name, claimed, Map.copyOf(innerClasses));
        }

        private static String className(Object[] pool, int classIndex) {
            return ((String) pool[(Integer) pool[classIndex]]).replace('/', '.');
        }

        private static void skipAttributes(DataInputStream in) throws IOException {
            int attributes = in.readUnsignedShort();
            for (int attribute = 0; attribute < attributes; attribute++) {
                in.readUnsignedShort();
                in.skipNBytes(in.readInt() & 0xFFFFFFFFL);
            }
        }
    }

    /**
     * Deny by default (code review of A27-U0, round 5): no production class depends on a Spring Security type outside
     * {@link #HARMLESS_SECURITY_TYPES}, except the classes of {@link #REVIEWED_SECURITY_USERS}. Five rounds each found a
     * route built from more Spring Security pieces; a list of forbidden pieces is always one short, so the library
     * itself is refused outside a reviewed list.
     *
     * <p>ArchUnit 1.4.2's dependencies (read in its jar, {@code Dependency} and {@code JavaClassDependencies}): calls,
     * constructor calls, field accesses, method and constructor references; inheritance with generic arguments; field,
     * parameter and return types with generic arguments; throws clauses; annotations and their class values;
     * {@code instanceof}; class literals; type parameters and their bounds. Not seen by ArchUnit: casts, local variable
     * types, caught exception types and a lambda's target interface; the class-file scan in
     * {@link #onlyReviewedClassesUseSpringSecurityBeyondTheHarmlessTypes} sees those.
     */
    static final ArchRule USES_SPRING_SECURITY = noClasses()
            .that(DescribedPredicate.describe(
                    "are not a reviewed Spring Security user",
                    (JavaClass javaClass) -> reviewedEntryOf(javaClass).isEmpty()))
            .should()
            .dependOnClassesThat(DescribedPredicate.describe(
                    "are Spring Security types outside the harmless list",
                    ScopingArchitectureTest::isGuardedSecurityType));

    @Test
    void onlyReviewedClassesUseSpringSecurityBeyondTheHarmlessTypes() throws IOException {
        USES_SPRING_SECURITY.check(PRODUCTION);
        Set<String> users = new TreeSet<>();
        Set<String> harmlessInUse = new TreeSet<>();
        Set<String> naming = new TreeSet<>();
        for (JavaClass javaClass : PRODUCTION) {
            for (Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                JavaClass target = dependency.getTargetClass();
                if (isGuardedSecurityType(target)) {
                    users.add(reviewedEntryOf(javaClass).orElse(javaClass.getName()));
                } else if (HARMLESS_SECURITY_TYPES.containsKey(target.getName())) {
                    harmlessInUse.add(target.getName());
                }
            }
            if (namesGuardedSecurityType(javaClass)) {
                naming.add(reviewedEntryInClassFiles(javaClass.getName()).orElse(javaClass.getName()));
            }
        }
        assertThat(users)
                .as(
                        "ArchUnit's view: the reviewed list is exactly the classes in use (an entry no longer in use leaves)")
                .containsExactlyInAnyOrderElementsOf(REVIEWED_SECURITY_USERS.keySet());
        assertThat(naming)
                .as("the class files' view: casts, local variables, caught types and lambda targets too")
                .containsExactlyInAnyOrderElementsOf(REVIEWED_SECURITY_USERS.keySet());
        assertThat(harmlessInUse)
                .as("every harmless type is in use")
                .containsExactlyInAnyOrderElementsOf(HARMLESS_SECURITY_TYPES.keySet());

        List<String> details = USES_SPRING_SECURITY
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                SecurityChainViolationFixtures.RogueSavedContextLogin.class,
                                SecurityChainViolationFixtures.RogueAuthenticationManager.class,
                                SecurityChainViolationFixtures.RogueUnlistedAccessType.class))
                .getFailureReport()
                .getDetails();
        assertThat(details)
                .as("Codex's round 5 route, in identity.internal")
                .anyMatch(line -> line.contains("$RogueSavedContextLogin."));
        assertThat(details)
                .as("a dependency by inheritance only")
                .anyMatch(line -> line.contains("$RogueAuthenticationManager"));
        assertThat(details)
                .as("an access-package type not on the harmless list")
                .anyMatch(line -> line.contains("$RogueUnlistedAccessType."));
    }

    /**
     * Main-application plan M3.9 (Errata G9): the password encoder's declaration moved from {@code IdentityConfiguration}
     * to {@code LocalSignInConfiguration}. The positive control: the new entry uses the password encoder types and the
     * old one no longer uses Spring Security at all (so its entry left the list). The planted unlisted class that
     * declares an encoder the same way is reported by the rule.
     */
    @Test
    void thePasswordEncoderIsDeclaredOnlyByTheReviewedLocalSignInConfiguration() {
        assertThat(PRODUCTION.get(LOCAL_SIGN_IN_CONFIGURATION).getDirectDependenciesFromSelf())
                .extracting(dependency -> dependency.getTargetClass().getName())
                .as("the positive control: the reviewed class declares the encoder")
                .contains(
                        "org.springframework.security.crypto.password.PasswordEncoder",
                        "org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder");
        assertThat(PRODUCTION
                        .get("gy.gov.moh.nphrl.labplatform.identity.internal.IdentityConfiguration")
                        .getDirectDependenciesFromSelf())
                .extracting(dependency -> dependency.getTargetClass())
                .as("IdentityConfiguration uses no Spring Security type any more")
                .noneMatch(ScopingArchitectureTest::isGuardedSecurityType);
        assertThat(REVIEWED_SECURITY_USERS)
                .containsKey(LOCAL_SIGN_IN_CONFIGURATION)
                .doesNotContainKey("gy.gov.moh.nphrl.labplatform.identity.internal.IdentityConfiguration");

        assertThat(USES_SPRING_SECURITY
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.RoguePasswordEncoderDeclaration.class))
                        .getFailureReport()
                        .getDetails())
                .as("an unlisted declaration of a password encoder")
                .anyMatch(line -> line.contains("$RoguePasswordEncoderDeclaration."));
    }

    /**
     * Main-application plan M3.10 (Errata G9): {@code SessionStartRefusedException} extends Spring Security's
     * {@code AuthenticationException} (Amendment 23) and is reviewed for exactly that. The positive control: the class
     * inherits from it and uses no other guarded type. The planted unlisted exception of the same kind is reported.
     */
    @Test
    void theSessionStartRefusalIsTheReviewedAuthenticationException() {
        JavaClass refused = PRODUCTION.get(SESSION_START_REFUSED);
        assertThat(refused.isAssignableTo("org.springframework.security.core.AuthenticationException"))
                .as("the positive control: it is an AuthenticationException")
                .isTrue();
        assertThat(refused.getDirectDependenciesFromSelf())
                .extracting(dependency -> dependency.getTargetClass())
                .filteredOn(ScopingArchitectureTest::isGuardedSecurityType)
                .extracting(JavaClass::getName)
                .as("and no other guarded type")
                .containsOnly("org.springframework.security.core.AuthenticationException");
        assertThat(REVIEWED_SECURITY_USERS).containsKey(SESSION_START_REFUSED);

        assertThat(USES_SPRING_SECURITY
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.RogueSessionRefusal.class))
                        .getFailureReport()
                        .getDetails())
                .as("an unlisted AuthenticationException of the same kind")
                .anyMatch(line -> line.contains("$RogueSessionRefusal"));
    }

    /**
     * Main-application plan M3.11 (Errata G9): the four session classes that use Spring Security, each with its
     * positive control (it uses what its entry says) and a planted unlisted class of the same kind that the rule
     * reports. The refusal's kind is {@code RogueSessionRefusal}, planted for M3.10's refusal of the same kind.
     */
    @Test
    void theSessionWiringClassesAreTheReviewedOnes() {
        assertThat(PRODUCTION
                        .get(SESSION_CONTEXT_REPOSITORY)
                        .isAssignableTo("org.springframework.security.web.context.SecurityContextRepository"))
                .as("the repository is a SecurityContextRepository")
                .isTrue();
        for (String token : List.of(SESSION_AUTHENTICATION, REQUEST_AUTHENTICATION)) {
            assertThat(PRODUCTION
                            .get(token)
                            .isAssignableTo("org.springframework.security.authentication.AbstractAuthenticationToken"))
                    .as(token + " is an AbstractAuthenticationToken")
                    .isTrue();
        }
        assertThat(PRODUCTION
                        .get(SESSION_ENDED)
                        .isAssignableTo("org.springframework.security.core.AuthenticationException"))
                .as("the session-ended refusal is an AuthenticationException")
                .isTrue();
        assertThat(REVIEWED_SECURITY_USERS)
                .containsKeys(
                        SESSION_CONTEXT_REPOSITORY, SESSION_AUTHENTICATION, REQUEST_AUTHENTICATION, SESSION_ENDED);

        List<String> details = USES_SPRING_SECURITY
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                SecurityChainViolationFixtures.RogueContextRepository.class,
                                SecurityChainViolationFixtures.RogueAuthenticationToken.class,
                                SecurityChainViolationFixtures.RogueSessionRefusal.class))
                .getFailureReport()
                .getDetails();
        assertThat(details).as("a second repository").anyMatch(line -> line.contains("$RogueContextRepository"));
        assertThat(details).as("a second token type").anyMatch(line -> line.contains("$RogueAuthenticationToken"));
        assertThat(details).as("a second refusal").anyMatch(line -> line.contains("$RogueSessionRefusal"));
    }

    /**
     * Main-application plan M3.12j (Errata G9): the forgery-protection token's repository and handler, each with its
     * positive control (it is what its entry says) and a planted unlisted class of the same kind that the rule reports.
     */
    @Test
    void theCsrfTokenClassesAreTheReviewedOnes() {
        assertThat(PRODUCTION
                        .get(CSRF_TOKEN_REPOSITORY)
                        .isAssignableTo("org.springframework.security.web.csrf.CsrfTokenRepository"))
                .as("the repository is a CsrfTokenRepository")
                .isTrue();
        assertThat(PRODUCTION
                        .get(CSRF_TOKEN_REQUEST_HANDLER)
                        .isAssignableTo("org.springframework.security.web.csrf.CsrfTokenRequestHandler"))
                .as("the handler is a CsrfTokenRequestHandler")
                .isTrue();
        assertThat(REVIEWED_SECURITY_USERS).containsKeys(CSRF_TOKEN_REPOSITORY, CSRF_TOKEN_REQUEST_HANDLER);

        List<String> details = USES_SPRING_SECURITY
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                SecurityChainViolationFixtures.RogueCsrfTokenRepository.class,
                                SecurityChainViolationFixtures.RogueCsrfTokenRequestHandler.class))
                .getFailureReport()
                .getDetails();
        assertThat(details).as("a second repository").anyMatch(line -> line.contains("$RogueCsrfTokenRepository"));
        assertThat(details).as("a second handler").anyMatch(line -> line.contains("$RogueCsrfTokenRequestHandler"));
    }

    /**
     * The firewall (M3-U5c, review round 3), with its positive control (it is Spring's strict one) and a planted unlisted
     * one that the rule reports.
     */
    @Test
    void theFirewallIsTheReviewedOne() {
        assertThat(PRODUCTION
                        .get(SECRET_HEADER_FIREWALL)
                        .isAssignableTo("org.springframework.security.web.firewall.StrictHttpFirewall"))
                .as("the firewall is Spring's strict one")
                .isTrue();
        assertThat(REVIEWED_SECURITY_USERS).containsKey(SECRET_HEADER_FIREWALL);

        assertThat(USES_SPRING_SECURITY
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.RogueFirewall.class))
                        .getFailureReport()
                        .getDetails())
                .as("a second firewall")
                .anyMatch(line -> line.contains("$RogueFirewall"));
    }

    /**
     * Main-application plan M3.12e (Errata G9): the CSRF bootstrap, with its positive control (it asks the application's
     * repository for the token) and a planted unlisted class doing the same that the rule reports.
     */
    @Test
    void theCsrfBootstrapIsTheReviewedOne() {
        assertThat(PRODUCTION.get(CSRF_CONTROLLER).getMethodCallsFromSelf())
                .as("the bootstrap asks the application's repository")
                .anyMatch(call -> call.getTargetOwner().getName().equals(CSRF_TOKEN_REPOSITORY)
                        && call.getName().equals("loadToken"));
        assertThat(REVIEWED_SECURITY_USERS).containsKey(CSRF_CONTROLLER);

        assertThat(USES_SPRING_SECURITY
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.RogueCsrfBootstrap.class))
                        .getFailureReport()
                        .getDetails())
                .as("a second bootstrap")
                .anyMatch(line -> line.contains("$RogueCsrfBootstrap"));
    }

    /**
     * Main-application plan M3.12 (Errata G9): the CSRF rule, with its positive control (it is a request matcher, and the
     * security configuration builds the chain with it) and a planted unlisted matcher that the rule reports.
     */
    @Test
    void theCsrfRuleIsTheReviewedOne() {
        assertThat(PRODUCTION
                        .get(SESSION_CSRF_RULE)
                        .isAssignableTo("org.springframework.security.web.util.matcher.RequestMatcher"))
                .as("the rule is a RequestMatcher")
                .isTrue();
        assertThat(PRODUCTION.get(SECURITY_CONFIGURATION).getConstructorCallsFromSelf())
                .as("the security configuration builds the chain with it")
                .anyMatch(call -> call.getTargetOwner().getName().equals(SESSION_CSRF_RULE));
        assertThat(REVIEWED_SECURITY_USERS).containsKey(SESSION_CSRF_RULE);

        assertThat(USES_SPRING_SECURITY
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.RogueCsrfRule.class))
                        .getFailureReport()
                        .getDetails())
                .as("a second rule")
                .anyMatch(line -> line.contains("$RogueCsrfRule"));
    }

    /**
     * Main-application plan M3.11: the classes {@link #MAKES_AN_AUTHENTICATION} admits make exactly the authentications
     * they are admitted for: the repository only {@code AppSessionAuthentication}; the two token classes only their own
     * {@code super(...)}; the filter only the request's two types. So admitting them lets no other authentication be
     * made there.
     */
    @Test
    void theSessionClassesMakeOnlyTheirOwnAuthentications() {
        assertThat(authenticationsMadeBy(SESSION_CONTEXT_REPOSITORY)).containsExactly(SESSION_AUTHENTICATION);
        assertThat(authenticationsMadeBy(SESSION_AUTHENTICATION))
                .containsExactly("org.springframework.security.authentication.AbstractAuthenticationToken");
        assertThat(authenticationsMadeBy(REQUEST_AUTHENTICATION))
                .containsExactly("org.springframework.security.authentication.AbstractAuthenticationToken");
        assertThat(authenticationsMadeBy(ACCESS_CONTEXT_FILTER))
                .containsExactlyInAnyOrder(
                        REQUEST_AUTHENTICATION,
                        "org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken");
        // The repository's nested deferred context changes the context only on the repository's behalf, and the rule
        // that admits it still reports a planted class that merely names itself after the repository.
        assertThat(CHANGES_THE_SECURITY_CONTEXT
                        .evaluate(new ClassFileImporter()
                                .importClasses(SecurityChainViolationFixtures.RogueContextRepository.class))
                        .getFailureReport()
                        .getDetails())
                .as("a planted repository is not the reviewed one")
                .anyMatch(line -> line.contains("$RogueContextRepository"));
    }

    /** The owners of every {@code Authentication} constructor {@code className}'s own code calls or references. */
    private static Set<String> authenticationsMadeBy(String className) {
        Set<String> made = new TreeSet<>();
        for (JavaAccess<?> access : PRODUCTION.get(className).getAccessesFromSelf()) {
            if (access.getName().equals(CONSTRUCTOR) && access.getTargetOwner().isAssignableTo(AUTHENTICATION)) {
                made.add(access.getTargetOwner().getName());
            }
        }
        return made;
    }

    /**
     * Code review of A27-U0, round 6: a {@code $} in a top-level class name inherits no reviewed exemption, in either
     * view. The planted {@code AccessScopeConfiguration$Rogue} is a separate top-level class in {@code identity.internal}
     * (declared at the end of {@code SecurityChainViolationFixtures.java}) that runs the saved-context sequence. Positive
     * controls: real nested classes of reviewed classes that exist today, a member record two levels deep
     * ({@code MeController$MeResponse$Department}), a member record ({@code AccessTokenIssuer$IssuedToken}) and an
     * anonymous class ({@code DevUserSeeder$1}), still belong to their reviewed classes in both views.
     */
    @Test
    void aDollarInATopLevelNameInheritsNoExemption() throws IOException {
        Map<String, String> nested = Map.of(
                ME_CONTROLLER + "$MeResponse$Department",
                ME_CONTROLLER,
                "gy.gov.moh.nphrl.labplatform.identity.internal.AccessTokenIssuer$IssuedToken",
                "gy.gov.moh.nphrl.labplatform.identity.internal.AccessTokenIssuer",
                DEV_USER_SEEDER + "$1",
                DEV_USER_SEEDER);
        for (Map.Entry<String, String> entry : nested.entrySet()) {
            assertThat(reviewedEntryOf(PRODUCTION.get(entry.getKey())))
                    .as("ArchUnit's view, the positive control: " + entry.getKey())
                    .contains(entry.getValue());
            assertThat(reviewedEntryInClassFiles(entry.getKey()))
                    .as("the class files' view, the positive control: " + entry.getKey())
                    .contains(entry.getValue());
        }
        assertThat(PRODUCTION.get(DEV_USER_SEEDER + "$1").isAnonymousClass())
                .as("the anonymous control is anonymous")
                .isTrue();

        Class<?> rogue = SecurityChainViolationFixtures.dollarNamedSecurityUser();
        JavaClass imported = new ClassFileImporter().importClasses(rogue).get(rogue);
        assertThat(rogue.getName())
                .as("the planted class's name begins with a reviewed class's name and a $")
                .isEqualTo("gy.gov.moh.nphrl.labplatform.identity.internal.AccessScopeConfiguration$Rogue");
        assertThat(reviewedEntryOf(imported))
                .as("ArchUnit's view: the $-named class")
                .isEmpty();
        assertThat(reviewedEntryInClassFiles(rogue.getName()))
                .as("the class files' view: the $-named class")
                .isEmpty();
        assertThat(namesGuardedSecurityType(imported))
                .as("the class files name a guarded type in it")
                .isTrue();
        assertThat(USES_SPRING_SECURITY
                        .evaluate(new ClassFileImporter().importClasses(rogue))
                        .getFailureReport()
                        .getDetails())
                .as("the rule reports it")
                .anyMatch(line -> line.contains("AccessScopeConfiguration$Rogue."));
    }

    /**
     * Round 6, suggestion 2: the class-file scan sees, on its own, each form ArchUnit does not import: a cast, a caught
     * type, a local variable's type and a lambda's target interface; and a class using only the harmless types is not
     * reported. Each planted class names its guarded type through that one form (its other mentions would be visible to
     * ArchUnit too). Where each planted class names its type (read with {@code javap}): the cast in a
     * {@code checkcast} constant; the caught type in the exception table and the handler's stack-map frame (no debug
     * entry names the caught variable); the local variable's type in the {@code LocalVariableTable} (debug
     * information, the compiler's {@code -g}, Maven's default) and also in the {@code StackMapTable}, because a branch
     * follows the store; the lambda's target in the invokedynamic descriptor. A local variable with no frame and no
     * debug entry would leave no trace in either view; that is harmless, because nothing can be called on the
     * variable without a method reference that both views see.
     */
    @Test
    void theClassFileScanSeesTheFormsArchUnitDoesNot() throws IOException {
        Map<String, Class<?>> forms = new LinkedHashMap<>();
        forms.put("a cast", SecurityChainViolationFixtures.BytecodeOnlyCast.class);
        forms.put("a caught type", SecurityChainViolationFixtures.BytecodeOnlyCatch.class);
        forms.put("a local variable's type", SecurityChainViolationFixtures.BytecodeOnlyLocal.class);
        forms.put("a lambda's target interface", SecurityChainViolationFixtures.BytecodeOnlyLambdaTarget.class);
        for (Map.Entry<String, Class<?>> form : forms.entrySet()) {
            Class<?> planted = form.getValue();
            assertThat(namesGuardedSecurityType(
                            new ClassFileImporter().importClasses(planted).get(planted)))
                    .as("the class-file scan sees " + form.getKey())
                    .isTrue();
        }
        Class<?> harmless = SecurityChainViolationFixtures.HarmlessOnly.class;
        assertThat(namesGuardedSecurityType(
                        new ClassFileImporter().importClasses(harmless).get(harmless)))
                .as("the negative control: harmless types only")
                .isFalse();
    }

    /** A {@code @PreAuthorize} expression is a SpEL string; it may only ask for a permission (see the harmless list). */
    @Test
    void preAuthorizeAsksOnlyForAPermission() {
        // Three forms are in use (found by the first run of this test, 21 Dec 2026: the operation endpoints ask
        // for any one of several permissions). Each names permissions only: no bean, no type, no method call.
        Pattern allowed = Pattern.compile(String.join(
                "|",
                "hasAuthority\\('[A-Z_]+'\\)",
                "hasAnyAuthority\\('[A-Z_]+'(, '[A-Z_]+')*\\)",
                "isAuthenticated\\(\\)"));
        List<String> expressions = new ArrayList<>();
        for (JavaClass javaClass : PRODUCTION) {
            expressions.addAll(preAuthorizeValues(javaClass));
        }

        assertThat(expressions)
                .as("the expressions in use")
                .isNotEmpty()
                .allMatch(value -> allowed.matcher(value).matches());
        List<String> planted = preAuthorizeValues(new ClassFileImporter()
                .importClasses(SecurityChainViolationFixtures.RogueExpression.class)
                .get(SecurityChainViolationFixtures.RogueExpression.class));
        // Round 6, suggestion 3: the planted expression is there, exactly, before it is checked (noneMatch passes on an
        // empty list).
        assertThat(planted)
                .as("the planted expression is extracted")
                .containsExactly(
                        "T(org.springframework.security.core.context.SecurityContextHolder).getContext() != null");
        assertThat(planted)
                .as("a planted expression that reaches into the security context")
                .noneMatch(value -> allowed.matcher(value).matches());
    }

    private static List<String> preAuthorizeValues(JavaClass javaClass) {
        List<String> values = new ArrayList<>();
        List<CanBeAnnotated> annotated = new ArrayList<>();
        annotated.add(javaClass);
        annotated.addAll(javaClass.getCodeUnits());
        for (CanBeAnnotated element : annotated) {
            if (element.isAnnotatedWith(PRE_AUTHORIZE)) {
                values.add(String.valueOf(((HasAnnotations<?>) element)
                        .getAnnotationOfType(PRE_AUTHORIZE)
                        .get("value")
                        .orElseThrow()));
            }
        }
        return values;
    }

    /** The bytecode backstop: whether the class file names a Spring Security type outside the harmless list. */
    private static boolean namesGuardedSecurityType(JavaClass javaClass) throws IOException {
        URI uri = javaClass.getSource().orElseThrow().getUri();
        String bytecode;
        try (InputStream in = uri.toURL().openStream()) {
            bytecode = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
        Matcher name = SECURITY_NAME_IN_BYTECODE.matcher(bytecode);
        while (name.find()) {
            if (!HARMLESS_SECURITY_TYPES.containsKey(name.group().replace('/', '.'))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Only the request filter opens a user scope: calls and method references alike (round 2, a neighbour of 2), with a
     * positive control and planted callers (round 3, finding 3), so that a renamed holder or method cannot leave the rule
     * checking nothing.
     */
    static final ArchRule OPENS_A_USER_SCOPE = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(ACCESS_CONTEXT_FILTER)
            .should()
            .accessTargetWhere(accessTo(HOLDER, "openUserScope"));

    @Test
    void onlyTheAccessContextFilterOpensAUserScope() {
        OPENS_A_USER_SCOPE.check(PRODUCTION);
        assertThat(PRODUCTION.get(ACCESS_CONTEXT_FILTER).getAccessesFromSelf())
                .as("the positive control: the filter opens the user scope")
                .anyMatch(accessTo(HOLDER, "openUserScope"));
        List<String> details = OPENS_A_USER_SCOPE
                .evaluate(new ClassFileImporter()
                        .importClasses(
                                ArchitectureViolationFixtures.RogueUserScope.class,
                                ArchitectureViolationFixtures.RogueUserScopeByReference.class))
                .getFailureReport()
                .getDetails();
        assertThat(details).anyMatch(line -> line.contains("$RogueUserScope."));
        assertThat(details).anyMatch(line -> line.contains("$RogueUserScopeByReference."));
    }

    @Test
    void grantRowsAreReachedThroughJpaOnlyByTheSeederWhichRunsInASystemScope() {
        noClasses()
                .that()
                .doNotHaveFullyQualifiedName(GRANT_ENTITY)
                .and()
                .doNotHaveFullyQualifiedName(GRANT_REPOSITORY)
                .and()
                .doNotHaveFullyQualifiedName(DEV_USER_SEEDER)
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName(GRANT_REPOSITORY)
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName(GRANT_ENTITY)
                .check(PRODUCTION);
        assertThat(PRODUCTION.get(DEV_USER_SEEDER).getMethodCallsFromSelf())
                .anyMatch(call -> call.getTarget().getOwner().getName().equals(HOLDER)
                        && call.getTarget().getName().equals("callInSystemScope"));
    }

    /**
     * Besides {@code IdentityLookup} (the {@code UserScope} bootstrap) and the grant entity, only the alert recipient
     * lookup (S3.3, D52) reads the grant table: user ids and role codes of one department's enabled lab heads and the
     * enabled Directors, and only inside the alerts listener's department task scope of that department (checked
     * before its SQL runs, proven in {@code QcAlertsIT}).
     */
    @Test
    void onlyIdentityLookupTheAlertRecipientLookupAndTheGrantEntityMentionTheGrantTableInBytecode() throws IOException {
        // String constants (SQL text, @Table names) are in the class file; comments are not.
        Set<String> mentioning = new TreeSet<>();
        for (JavaClass javaClass : PRODUCTION) {
            if (bytecodeContains(javaClass, "user_department_role")) {
                mentioning.add(javaClass.getName());
            }
        }

        assertThat(mentioning).containsExactlyInAnyOrder(IDENTITY_LOOKUP, ALERT_RECIPIENT_LOOKUP, GRANT_ENTITY);
    }

    private static final String SESSION_SERVICE = "gy.gov.moh.nphrl.labplatform.identity.internal.SessionService";

    /**
     * Main-application plan M3.10, section 5a (c): "Nothing else in the code reads or writes {@code user_session}". Only
     * the session service names the table among its constants (its SQL); a planted class that names it is found by the
     * same scan, so the rule can fail.
     */
    @Test
    void onlyTheSessionServiceMentionsTheSessionTableInBytecode() throws IOException {
        assertThat(mentioning(PRODUCTION, "user_session")).containsExactly(SESSION_SERVICE);
        assertThat(mentioning(
                        new ClassFileImporter().importClasses(ArchitectureViolationFixtures.SessionTableReader.class),
                        "user_session"))
                .containsExactly(ArchitectureViolationFixtures.SessionTableReader.class.getName());
    }

    private static final String SESSION_CHECK_CONNECTIONS =
            "gy.gov.moh.nphrl.labplatform.identity.internal.SessionCheckConnections";

    /**
     * Main-application plan M3.10a, section 5a (c), "Where the second pool lives": only the session service depends on
     * the session-check connections (the private pool), so the check's one read stays the service's. The connections
     * class and its own nested answer types are left out of the rule's subjects; a planted reader fails it.
     */
    static final ArchRule ONLY_THE_SESSION_SERVICE_USES_THE_CHECK_POOL = noClasses()
            .that()
            .doNotHaveFullyQualifiedName(SESSION_SERVICE)
            .and()
            .haveNameNotMatching(Pattern.quote(SESSION_CHECK_CONNECTIONS) + "(\\$.*)?")
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName(SESSION_CHECK_CONNECTIONS)
            .because("the session check reads on its own pool only for the session service (plan M3.10a)");

    @Test
    void onlyTheSessionServiceUsesTheSessionCheckConnections() {
        ONLY_THE_SESSION_SERVICE_USES_THE_CHECK_POOL.check(PRODUCTION);
        assertThat(ONLY_THE_SESSION_SERVICE_USES_THE_CHECK_POOL
                        .evaluate(new ClassFileImporter()
                                .importClasses(SessionCheckArchitectureFixtures.RogueCheckReader.class))
                        .getFailureReport()
                        .getDetails())
                .as("the planted reader is reported")
                .anyMatch(line -> line.contains("RogueCheckReader"));
        assertThat(PRODUCTION.get(SESSION_SERVICE).getDirectDependenciesFromSelf())
                .as("the allowed class really is the user (the rule is not vacuous)")
                .anyMatch(dependency -> dependency.getTargetClass().getName().equals(SESSION_CHECK_CONNECTIONS));
    }

    /**
     * Unit M3-U4, final code review, suggestion 2: the session check's read runs inside its catch-all. Every database
     * call of {@code SessionCheckConnections} (a {@code JdbcClient} statement, a {@code JdbcTemplate} query, execute or
     * update, a connection taken from a data source) is made from a lambda declared in {@code read}, never from
     * {@code read}'s own body or from another method (ArchUnit 1.4.2 attributes a lambda's calls to the method that
     * declares it and marks them as declared in a lambda, {@code ClassFileImportRecord}); {@code read} itself calls
     * {@code unavailableOnFailure}; and {@code unavailableOnFailure} calls {@code Supplier.get} inside a try block that
     * catches exactly {@code RuntimeException}. So a later change that reads outside the catch-all (a {@code catch
     * (DataAccessException)} around the statement in {@code read} again, or a second reading method) turns this red,
     * which {@code SessionCheckConnectionsTest} (it calls the helper only) cannot see; a planted class shows the rule
     * can fail. The one exception: {@code borrowForTest} takes a raw connection for the integration tests, and no
     * production class calls it. What it cannot see: a lambda declared in {@code read} that is handed to something other
     * than {@code unavailableOnFailure}, and a database call made in another class that {@code read} calls.
     */
    @Test
    void theSessionChecksReadRunsInsideItsCatchAll() {
        JavaClass connections = PRODUCTION.get(SESSION_CHECK_CONNECTIONS);

        assertThat(catchAllFindings(connections)).isEmpty();
        assertThat(connections.getMethodCallsFromSelf().stream()
                        .filter(call -> isCheckDatabaseCall(call)
                                && call.getOrigin().getName().equals("read")
                                && call.isDeclaredInLambda()))
                .as("the rule is not vacuous: the read's statement is found, in its lambda")
                .anyMatch(call -> call.getTarget().getName().equals("sql"))
                .anyMatch(call -> call.getTarget().getName().equals("optional"));
        for (JavaClass javaClass : PRODUCTION) {
            if (!javaClass.getName().equals(SESSION_CHECK_CONNECTIONS)) {
                assertThat(javaClass.getMethodCallsFromSelf())
                        .as("%s: borrowForTest is for the integration tests only", javaClass.getName())
                        .noneMatch(call -> call.getTargetOwner().getName().equals(SESSION_CHECK_CONNECTIONS)
                                && call.getTarget().getName().equals("borrowForTest"));
            }
        }
        JavaClass planted = new ClassFileImporter()
                .importClasses(SessionCheckArchitectureFixtures.ReadOutsideTheCatchAll.class)
                .get(SessionCheckArchitectureFixtures.ReadOutsideTheCatchAll.class);
        assertThat(catchAllFindings(planted))
                .as("the planted read outside the catch-all is reported")
                .anyMatch(finding -> finding.contains("ReadOutsideTheCatchAll.read(")
                        && finding.contains("outside read's catch-all"));
    }

    /** What breaks the rule of {@link #theSessionChecksReadRunsInsideItsCatchAll} in one class, as text. */
    private static List<String> catchAllFindings(JavaClass connections) {
        List<String> findings = new ArrayList<>();
        for (JavaMethodCall call : connections.getMethodCallsFromSelf()) {
            if (!isCheckDatabaseCall(call)) {
                continue;
            }
            String origin = call.getOrigin().getName();
            boolean inReadsLambda = origin.equals("read") && call.isDeclaredInLambda();
            boolean testBorrow =
                    origin.equals("borrowForTest") && call.getTarget().getName().equals("getConnection");
            if (!inReadsLambda && !testBorrow) {
                findings.add(call.getOrigin().getFullName() + " makes a database call outside read's catch-all: "
                        + call.getTarget().getFullName());
            }
        }
        boolean readUsesTheCatchAll = connections.getMethodCallsFromSelf().stream()
                .anyMatch(call -> call.getOrigin().getName().equals("read")
                        && !call.isDeclaredInLambda()
                        && call.getTargetOwner().equals(connections)
                        && call.getTarget().getName().equals("unavailableOnFailure"));
        if (!readUsesTheCatchAll) {
            findings.add(connections.getName() + ".read does not hand its reading to unavailableOnFailure");
        }
        Optional<JavaMethod> helper = connections.tryGetMethod("unavailableOnFailure", Supplier.class);
        boolean catchesEveryRuntimeFailure = helper.map(method -> method.getTryCatchBlocks().stream()
                        .anyMatch(block -> block.getCaughtThrowables().stream()
                                        .map(JavaClass::getName)
                                        .toList()
                                        .equals(List.of(RuntimeException.class.getName()))
                                && block.getAccessesContainedInTryBlock().stream()
                                        .anyMatch(access -> access.getTargetOwner()
                                                        .getName()
                                                        .equals(Supplier.class.getName())
                                                && access.getName().equals("get"))))
                .orElse(false);
        if (!catchesEveryRuntimeFailure) {
            findings.add(connections.getName()
                    + ".unavailableOnFailure does not call Supplier.get inside a catch of exactly RuntimeException");
        }
        return findings;
    }

    /**
     * A database call of the session check: a {@code JdbcClient} statement (not {@code JdbcClient.create}, which only
     * wraps the template), a {@code JdbcTemplate} or {@code JdbcOperations} query, execute or update, or a connection
     * taken ({@code getConnection}).
     */
    private static boolean isCheckDatabaseCall(JavaMethodCall call) {
        String owner = call.getTargetOwner().getName();
        String name = call.getTarget().getName();
        if (owner.startsWith("org.springframework.jdbc.core.simple.JdbcClient")) {
            return !name.equals("create");
        }
        if (owner.startsWith("org.springframework.jdbc.core.")) {
            return name.startsWith("query")
                    || name.startsWith("execute")
                    || name.startsWith("update")
                    || name.startsWith("batchUpdate");
        }
        return name.equals("getConnection");
    }

    private static Set<String> mentioning(JavaClasses classes, String text) throws IOException {
        Set<String> mentioning = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            if (bytecodeContains(javaClass, text)) {
                mentioning.add(javaClass.getName());
            }
        }
        return mentioning;
    }

    private static boolean bytecodeContains(JavaClass javaClass, String text) throws IOException {
        URI uri = javaClass.getSource().orElseThrow().getUri();
        try (InputStream in = uri.toURL().openStream()) {
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1).contains(text);
        }
    }

    // ==== X70, duty 4: ids and times from the server only (code review of unit M3-U4a, round 1, finding 1) ====

    private static final String SESSION_CLOCK = "gy.gov.moh.nphrl.labplatform.identity.internal.SessionClock";
    private static final String ADMITTED_SESSION =
            "gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults$AdmittedSession";

    /**
     * The session service's lifetime methods and their only callers (Errata 4 to section 5a, X70). A method with no
     * caller today ({@code recordActivity} until M3.13, {@code endAllFor} until M3.31) has none; a new caller is added
     * here after review.
     */
    static final Map<String, Set<String>> SESSION_SERVICE_CALLERS = Map.of(
            "start", Set.of("gy.gov.moh.nphrl.labplatform.identity.internal.LocalSignInService"),
            "admit", Set.of(SESSION_CONTEXT_REPOSITORY),
            "end", Set.of("gy.gov.moh.nphrl.labplatform.identity.internal.SessionController"),
            "stillValid", Set.of("gy.gov.moh.nphrl.labplatform.identity.internal.AdmittedRequestCommitGuard"),
            "reap", Set.of("gy.gov.moh.nphrl.labplatform.identity.internal.SessionStartupReap"),
            "recordActivity", Set.of(),
            "endAllFor", Set.of());

    /** The methods whose session id must come from the admitted session ({@code AdmittedSession.sessionId()}). */
    private static final Set<String> TAKES_THE_ADMITTED_ID = Set.of("end", "recordActivity", "stillValid");

    /** Request values no caller of the session service reads (the cookie itself is read through SessionCookies). */
    private static final Set<String> REQUEST_VALUE_READS = Set.of(
            "getParameter",
            "getParameterValues",
            "getParameterMap",
            "getParameterNames",
            "getHeader",
            "getHeaders",
            "getQueryString",
            "getPathInfo",
            "getInputStream",
            "getReader");

    /** Spring MVC's bindings of a request value to a handler parameter. */
    private static final Set<String> BINDING_ANNOTATIONS = Set.of(
            "org.springframework.web.bind.annotation.RequestParam",
            "org.springframework.web.bind.annotation.PathVariable",
            "org.springframework.web.bind.annotation.RequestHeader",
            "org.springframework.web.bind.annotation.RequestBody",
            "org.springframework.web.bind.annotation.CookieValue",
            "org.springframework.web.bind.annotation.MatrixVariable",
            "org.springframework.web.bind.annotation.ModelAttribute",
            "org.springframework.web.bind.annotation.RequestPart");

    /** Time sources other than the session clock. */
    private static final Set<String> OTHER_TIME_SOURCES = Set.of(
            "java.time.Instant.now",
            "java.time.OffsetDateTime.now",
            "java.time.ZonedDateTime.now",
            "java.time.LocalDateTime.now",
            "java.time.LocalDate.now",
            "java.time.Clock.instant",
            "java.time.Clock.millis",
            "java.lang.System.currentTimeMillis");

    /**
     * X70's "ids and times from the server only", pinned as a structure rule (main-application plan, Errata 4 to
     * section 5a, X70, the second bullet; duty 4 of unit M3-U4's privacy review; code review of unit M3-U4a, round 1,
     * finding 1):
     *
     * <ul>
     *   <li>{@code SessionService}'s lifetime methods are called, or referred to ({@code sessions::end}; privacy confirm
     *       of unit M3-U5), only by their named callers ({@link #SESSION_SERVICE_CALLERS}), checked as an exact map over
     *       the production classes. <b>What this cannot see:</b> a call by reflection, and who runs a reference that a
     *       named caller made and handed on;
     *   <li>no caller takes a session id or a time from the request: no method that calls the service has a parameter
     *       Spring MVC binds from the request, no caller reads a request parameter, header, path or body (also through
     *       Spring's web request, {@code RequestContextHolder} or {@code CurrentRequest.get}), and each call of
     *       {@code end}, {@code recordActivity} or {@code stillValid} is made by a method that reads the admitted
     *       session's id;
     *   <li>the session clock is the only time source of the callers and of the service itself: each call that passes a
     *       time is made by a method that reads {@code SessionClock.now()}, and none reads {@link #OTHER_TIME_SOURCES}.
     *       The reads of a request value and of a time source are looked for as calls, so <b>a read by a method
     *       reference</b> ({@code Instant::now}) in a named caller is not seen;
     *   <li>the admission time ({@code AdmittedSession.admittedAt()}): each method, constructor or static initialiser
     *       that reads it, by a call or a method reference, uses {@code stillValid} and no other lifetime method in the
     *       same body (Erratum 7 to section 5a, X145 (k), its explicit form; X66 forbids passing it to
     *       {@code recordActivity}). {@code stillValid} takes no other time, so there are no two to swap.
     *       <b>What this cannot see:</b> the value handed on, to a helper, a field or a caller, that passes it to another
     *       lifetime method. {@link #READS_THE_ADMISSION_TIME_ONLY} names the one method exempt from calling
     *       {@code stillValid}, which then calls no lifetime method at all
     *       ({@link #theListedAdmissionReaderCallsNoLifetimeMethod}).
     * </ul>
     *
     * The id and the time are judged per call, on the calling method (the code confirm round's suggestion 1). The session
     * cookie's value, which {@code admit} and {@code start} take, is the credential itself, read through
     * {@code SessionCookies}. Six planted callers: {@code SecurityChainViolationFixtures.RogueSessionEnder} (a second
     * caller of {@code end} with an id from a request parameter and {@code Instant.now()}), reported on each count;
     * {@code RogueSplitCaller} (both read properly in one method, an id of its own and the admission time in another),
     * reported for the second method only; {@code RogueAdmissionTimeCaller} (the clock and the admitted id read in one
     * method that still passes the admission time as the time of {@code end}), reported for the admission time only; and
     * {@code RogueAdmissionTimeReference} and {@code RogueAdmissionTimeConstructor}, which do the same by a method
     * reference and in a constructor; and {@code RogueSessionServiceReference}, which never calls the service and hands
     * out {@code sessions::end}.
     */
    @Test
    void theSessionServiceGetsIdsAndTimesFromTheServerOnly() {
        Map<String, Set<String>> callers = new TreeMap<>();
        SESSION_SERVICE_CALLERS.keySet().forEach(method -> callers.put(method, new TreeSet<>()));
        for (JavaClass javaClass : PRODUCTION) {
            for (JavaAccess<?> call : methodCallsAndReferences(javaClass)) {
                String caller = call.getOriginOwner().getName();
                if (call.getTargetOwner().getName().equals(SESSION_SERVICE)
                        && SESSION_SERVICE_CALLERS.containsKey(call.getName())
                        && !caller.equals(SESSION_SERVICE)) {
                    callers.get(call.getName()).add(caller);
                }
            }
        }
        assertThat(callers)
                .as("the session service's callers, by method (a new caller is added after review)")
                .isEqualTo(new TreeMap<>(SESSION_SERVICE_CALLERS));
        assertThat(sessionServiceFindings(PRODUCTION)).isEmpty();

        JavaClasses planted =
                new ClassFileImporter().importClasses(SecurityChainViolationFixtures.RogueSessionEnder.class);
        assertThat(sessionServiceFindings(planted))
                .as("the planted second caller of end is reported on each count")
                .anyMatch(finding -> finding.contains("RogueSessionEnder") && finding.contains("not a named caller"))
                .anyMatch(finding -> finding.contains("RogueSessionEnder") && finding.contains("request value"))
                .anyMatch(finding -> finding.contains("RogueSessionEnder") && finding.contains("admitted session"))
                .anyMatch(finding -> finding.contains("RogueSessionEnder") && finding.contains("time source"));
        // The code confirm round's suggestion 1: the id and the time are judged per call, on the calling method. The
        // planted split caller reads both properly in one method and, in another, passes an id of its own and the
        // admission time as the time, and reads the request through CurrentRequest and RequestContextHolder.
        List<String> split = sessionServiceFindings(
                new ClassFileImporter().importClasses(SecurityChainViolationFixtures.RogueSplitCaller.class));
        assertThat(split)
                .as("the split caller's second method is reported, per call")
                .anyMatch(finding -> finding.contains("endWithAnIdOfItsOwn") && finding.contains("admitted session"))
                .anyMatch(finding -> finding.contains("endWithAnIdOfItsOwn") && finding.contains("SessionClock.now"))
                .anyMatch(finding -> finding.contains("readsTheRequest") && finding.contains("request value"));
        assertThat(split)
                .as("its first method, which reads both properly, is not")
                .noneMatch(finding -> finding.contains("endProperly")
                        && (finding.contains("admitted session") || finding.contains("SessionClock.now")));
        // Erratum 7 to section 5a, X145 (k): the time judged by its value, in the explicit form (the admission time
        // reaches stillValid alone). The planted caller reads the clock and the admitted id in one method, so the
        // per-method checks pass it, and still passes the admission time as the time of end: reported. The production
        // callers stay clean above, the commit guard's stillValid with the admission time among them.
        List<String> admissionTime = sessionServiceFindings(
                new ClassFileImporter().importClasses(SecurityChainViolationFixtures.RogueAdmissionTimeCaller.class));
        assertThat(admissionTime)
                .as("the caller that passes the admission time as end's time is reported for it")
                .anyMatch(finding -> finding.contains("endAtTheAdmissionTime") && finding.contains("(admission time)"));
        assertThat(admissionTime)
                .as("and only for it: the per-method checks of the id and the clock pass it")
                .noneMatch(finding -> finding.contains("endAtTheAdmissionTime")
                        && (finding.contains("admitted session's id") || finding.contains("SessionClock.now in")));
        // The privacy confirm of unit M3-U5: a class that only refers to a lifetime method is a caller too.
        assertThat(sessionServiceFindings(new ClassFileImporter()
                        .importClasses(SecurityChainViolationFixtures.RogueSessionServiceReference.class)))
                .as("a lifetime method handed out by a method reference is reported on each count")
                .anyMatch(finding -> finding.contains("handsOutTheEnd") && finding.contains("not a named caller"))
                .anyMatch(finding -> finding.contains("handsOutTheEnd") && finding.contains("admitted session"))
                .anyMatch(finding -> finding.contains("handsOutTheEnd") && finding.contains("SessionClock.now"));
        // The reviews of unit M3-U5, round 1: the same by a method reference, and in a constructor.
        assertThat(sessionServiceFindings(new ClassFileImporter()
                        .importClasses(SecurityChainViolationFixtures.RogueAdmissionTimeReference.class)))
                .as("a read by a method reference is reported")
                .anyMatch(finding -> finding.contains("endByAReference") && finding.contains("(admission time)"));
        assertThat(sessionServiceFindings(new ClassFileImporter()
                        .importClasses(SecurityChainViolationFixtures.RogueAdmissionTimeConstructor.class)))
                .as("a read in a constructor is reported")
                .anyMatch(finding -> finding.contains("RogueAdmissionTimeConstructor.<init>")
                        && finding.contains("(admission time)"));
    }

    /**
     * The lifetime methods that take a time (all but {@code endAllFor}, which takes none). {@code stillValid} takes the
     * admission time only and reads the clock itself, after its read; it stays on the list, so its caller must read the
     * clock too: the commit guard does, for the request budget.
     */
    private static final Set<String> TAKES_A_TIME =
            Set.of("start", "admit", "end", "stillValid", "reap", "recordActivity");

    /** Whether {@code call} reads a value of the request: the servlet request, Spring's web request or its holder. */
    private static boolean readsARequestValue(JavaMethodCall call) {
        JavaClass owner = call.getTargetOwner();
        String name = call.getName();
        return (owner.isAssignableTo("jakarta.servlet.ServletRequest") && REQUEST_VALUE_READS.contains(name))
                || (owner.isAssignableTo("org.springframework.web.context.request.WebRequest")
                        && (name.startsWith("getHeader") || name.startsWith("getParameter")))
                || owner.getName().equals("org.springframework.web.context.request.RequestContextHolder")
                || (owner.getName().equals("org.springframework.web.context.request.ServletRequestAttributes")
                        && name.equals("getRequest"))
                || (owner.getName().equals("gy.gov.moh.nphrl.labplatform.identity.internal.CurrentRequest")
                        && name.equals("get"));
    }

    /** Every method {@code javaClass} calls or refers to ({@code sessions::end}); both have an origin and a target. */
    private static List<JavaAccess<?>> methodCallsAndReferences(JavaClass javaClass) {
        List<JavaAccess<?>> accesses = new ArrayList<>(javaClass.getMethodCallsFromSelf());
        accesses.addAll(javaClass.getMethodReferencesFromSelf());
        return accesses;
    }

    /** What breaks {@link #theSessionServiceGetsIdsAndTimesFromTheServerOnly} in {@code classes}, as text. */
    private static List<String> sessionServiceFindings(JavaClasses classes) {
        List<String> findings = new ArrayList<>();
        Set<String> callers = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            for (JavaAccess<?> call : methodCallsAndReferences(javaClass)) {
                if (!call.getTargetOwner().getName().equals(SESSION_SERVICE)
                        || !SESSION_SERVICE_CALLERS.containsKey(call.getName())) {
                    continue;
                }
                JavaClass caller = call.getOriginOwner();
                if (caller.getName().equals(SESSION_SERVICE)) {
                    continue;
                }
                callers.add(caller.getName());
                String origin = call.getOrigin().getFullName();
                if (!SESSION_SERVICE_CALLERS.get(call.getName()).contains(caller.getName())) {
                    findings.add(origin + " calls SessionService." + call.getName() + " and is not a named caller");
                }
                if (call.getOrigin().getParameters().stream()
                        .anyMatch(parameter -> BINDING_ANNOTATIONS.stream().anyMatch(parameter::isAnnotatedWith))) {
                    findings.add(
                            origin + " passes a request value (a parameter bound from the request) to SessionService");
                }
                // Per call: the calling method itself reads the admitted session's id, and the session clock.
                Set<JavaMethodCall> inTheMethod = call.getOrigin().getMethodCallsFromSelf();
                if (TAKES_THE_ADMITTED_ID.contains(call.getName())
                        && inTheMethod.stream()
                                .noneMatch(
                                        read -> read.getTargetOwner().getName().equals(ADMITTED_SESSION)
                                                && read.getName().equals("sessionId"))) {
                    findings.add(origin + " calls SessionService." + call.getName()
                            + " without reading the admitted session's id in the same method");
                }
                if (TAKES_A_TIME.contains(call.getName())
                        && inTheMethod.stream()
                                .noneMatch(
                                        read -> read.getTargetOwner().getName().equals(SESSION_CLOCK)
                                                && read.getName().equals("now"))) {
                    findings.add(origin + " calls SessionService." + call.getName()
                            + " without reading SessionClock.now in the same method (time source)");
                }
            }
        }
        findings.addAll(admissionTimeFindings(classes, READS_THE_ADMISSION_TIME_ONLY.keySet()));
        if (classes.contain(SESSION_SERVICE)) {
            callers.add(SESSION_SERVICE);
        }
        for (String name : callers) {
            for (JavaMethodCall call : classes.get(name).getMethodCallsFromSelf()) {
                String target = call.getTargetOwner().getName() + "." + call.getName();
                if (readsARequestValue(call)) {
                    findings.add(call.getOrigin().getFullName() + " reads a request value (" + target
                            + ") in a caller of SessionService");
                }
                if (OTHER_TIME_SOURCES.contains(target)) {
                    findings.add(call.getOrigin().getFullName() + " uses a time source other than SessionClock ("
                            + target + ")");
                }
            }
        }
        return findings;
    }

    // ==== The one method that reads the admission time and calls no lifetime method (S5.10p; section 5c, E197) ====

    /**
     * The methods, by full name with the reason, that read {@code AdmittedSession.admittedAt()} and call no lifetime
     * method of the session service: for every other method the calls stay exactly {@code stillValid}. A new entry is
     * added here after review.
     */
    static final Map<String, String> READS_THE_ADMISSION_TIME_ONLY = Map.of(
            "gy.gov.moh.nphrl.labplatform.identity.internal.RequestAdmissionReader.sinceAdmission()",
            "measures the time since the admission for identity.RequestAdmission and hands on a duration, never the time");

    /**
     * What the exemption lets through, and what it does not (main-application plan, Erratum 7 to section 5c, E197): each
     * listed method exists, reads the time, returns an {@code Optional<Duration>}, and its class keeps no
     * {@code Instant}, so an edit that kept or handed on the time itself is red. Reported: a method of the same shape
     * that is not listed ({@code RequestAdmissionViolationFixtures.UnlistedAdmissionReader}); and a method treated as
     * listed that calls a lifetime method all the same, {@code end} (a planted one) or {@code stillValid} (the commit
     * guard's own). <b>What this cannot see:</b> the time handed on by another way than the return value or a field, for
     * example as the argument of a helper.
     *
     * <p>And the seam itself hands on durations only (privacy review of unit S5-U4h, round 1, note 1): the public type
     * declares exactly its two methods, and its implementation reads nothing of the admitted session but the time, so
     * neither can come to hand out a session id, a binding or a deadline unseen.
     *
     * <p>And the list has exactly one entry: a second reader that calls no lifetime method is reported until it is listed
     * and turns nothing red once it is, so a new entry changes the count here, for a reviewer to see.
     */
    @Test
    void theListedAdmissionReaderCallsNoLifetimeMethod() {
        for (String listed : READS_THE_ADMISSION_TIME_ONLY.keySet()) {
            JavaCodeUnit reader = PRODUCTION.stream()
                    .flatMap(javaClass -> javaClass.getCodeUnits().stream())
                    .filter(unit -> unit.getFullName().equals(listed))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("listed, and no production method: " + listed));
            assertThat(readsTheAdmissionTime(reader))
                    .as("%s reads the time", listed)
                    .isTrue();
            assertThat(reader.getReturnType().getName())
                    .as("%s hands on a duration", listed)
                    .isEqualTo("java.util.Optional<java.time.Duration>");
            assertThat(reader.getOwner().getFields())
                    .as("the class of %s keeps no time", listed)
                    .noneMatch(field -> field.getAllInvolvedRawTypes().stream()
                            .anyMatch(type -> type.getName().equals("java.time.Instant")));
        }
        assertThat(PRODUCTION
                        .get("gy.gov.moh.nphrl.labplatform.identity.RequestAdmission")
                        .getAllMethods())
                .as("the seam's methods")
                .extracting(method -> method.getReturnType().getName() + " " + method.getName()
                        + method.getRawParameterTypes().stream()
                                .map(JavaClass::getName)
                                .toList())
                .containsExactlyInAnyOrder(
                        "java.util.Optional<java.time.Duration> sinceAdmission[]",
                        "java.time.Duration requestBudget[]");
        assertThat(
                        PRODUCTION
                                .get("gy.gov.moh.nphrl.labplatform.identity.internal.RequestAdmissionReader")
                                .getCodeUnits()
                                .stream()
                                .flatMap(unit -> methodsUsedIn(unit).stream())
                                .filter(read -> read.getTargetOwner().getName().equals(ADMITTED_SESSION))
                                .map(JavaAccess::getName))
                .as("what the seam's implementation reads of the admitted session")
                .containsOnly("admittedAt");

        assertThat(sessionServiceFindings(new ClassFileImporter()
                        .importClasses(RequestAdmissionViolationFixtures.UnlistedAdmissionReader.class)))
                .as("a second reader of the same shape is not exempt")
                .anyMatch(finding -> finding.contains("UnlistedAdmissionReader.sinceAdmission()")
                        && finding.contains("not stillValid alone (admission time)"));

        JavaClasses ender =
                new ClassFileImporter().importClasses(SecurityChainViolationFixtures.RogueAdmissionTimeCaller.class);
        assertThat(admissionTimeFindings(ender, readersOfTheAdmissionTime(ender)))
                .as("a listed method that passes the time to end is reported")
                .singleElement()
                .asString()
                .contains("endAtTheAdmissionTime", "listed as reading it only", "[end]");
        Set<String> productionReaders = readersOfTheAdmissionTime(PRODUCTION);
        assertThat(admissionTimeFindings(PRODUCTION, productionReaders))
                .as("were the commit guard listed, its call of stillValid would be reported")
                .singleElement()
                .asString()
                .contains("AdmittedRequestCommitGuard", "listed as reading it only", "[stillValid]");

        assertThat(READS_THE_ADMISSION_TIME_ONLY)
                .as("the methods exempt from calling stillValid: a second one is a reviewed change of this number")
                .hasSize(1);
    }

    /** The full names of the code units of {@code classes}, the session service's own left out, that read the time. */
    private static Set<String> readersOfTheAdmissionTime(JavaClasses classes) {
        Set<String> readers = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            if (!javaClass.getName().equals(SESSION_SERVICE)) {
                javaClass.getCodeUnits().stream()
                        .filter(ScopingArchitectureTest::readsTheAdmissionTime)
                        .forEach(unit -> readers.add(unit.getFullName()));
            }
        }
        return readers;
    }

    /** Whether the body of {@code unit} reads {@code AdmittedSession.admittedAt()}, by a call or a method reference. */
    private static boolean readsTheAdmissionTime(JavaCodeUnit unit) {
        return methodsUsedIn(unit).stream()
                .anyMatch(read -> read.getTargetOwner().getName().equals(ADMITTED_SESSION)
                        && read.getName().equals("admittedAt"));
    }

    private static List<JavaAccess<?>> methodsUsedIn(JavaCodeUnit unit) {
        List<JavaAccess<?>> inTheBody = new ArrayList<>(unit.getMethodCallsFromSelf());
        inTheBody.addAll(unit.getMethodReferencesFromSelf());
        return inTheBody;
    }

    /**
     * Erratum 7 to section 5a, X145 (k), its explicit form (X66 forbids passing the admission time to
     * {@code recordActivity}, and no other lifetime method may take it as its time): any code unit of {@code classes} (a
     * method, a constructor, a static initialiser) that reads {@code AdmittedSession.admittedAt()}, by a call or a method
     * reference, uses {@code stillValid} and no other of the service's lifetime methods, or, when it is one of
     * {@code readsTheTimeOnly}, none of them. Reading the clock in the same body does not excuse it. What this cannot see
     * is in the note of {@link #theSessionServiceGetsIdsAndTimesFromTheServerOnly}.
     */
    private static List<String> admissionTimeFindings(JavaClasses classes, Set<String> readsTheTimeOnly) {
        List<String> findings = new ArrayList<>();
        for (JavaClass javaClass : classes) {
            if (javaClass.getName().equals(SESSION_SERVICE)) {
                continue;
            }
            for (JavaCodeUnit unit : javaClass.getCodeUnits()) {
                if (!readsTheAdmissionTime(unit)) {
                    continue;
                }
                Set<String> lifetimeCalls = new TreeSet<>();
                methodsUsedIn(unit).stream()
                        .filter(call -> call.getTargetOwner().getName().equals(SESSION_SERVICE)
                                && SESSION_SERVICE_CALLERS.containsKey(call.getName()))
                        .forEach(call -> lifetimeCalls.add(call.getName()));
                boolean listed = readsTheTimeOnly.contains(unit.getFullName());
                if (!lifetimeCalls.equals(listed ? Set.of() : Set.of("stillValid"))) {
                    findings.add(unit.getFullName()
                            + " reads the admission time (AdmittedSession.admittedAt)"
                            + (listed ? ", is listed as reading it only," : "")
                            + " and calls SessionService " + lifetimeCalls
                            + (listed ? ", not none" : ", not stillValid alone") + " (admission time)");
                }
            }
        }
        return findings;
    }
}
