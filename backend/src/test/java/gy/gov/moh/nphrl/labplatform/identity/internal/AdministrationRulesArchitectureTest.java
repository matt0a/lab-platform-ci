package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import gy.gov.moh.nphrl.labplatform.ClassFileStrings;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Administration refuses under D331's and D345's rules only through the one decision (main-application plan, section
 * 5a, Errata 4 to section 5a, X46; step M3.4d): {@link GivableRoles} is used only by {@link AdministrationRules}, and
 * the three fixed answers {@link Problems#roleNotGivable()}, {@link Problems#adminAccountProtected()} and
 * {@link Problems#lastAdmin()} are built only in {@link AdministrationRules#problemFor}. Calls, method references and
 * field reads alike ({@link JavaClass#getAccessesFromSelf()}), over every production class.
 *
 * <p>Written before its callers: no endpoint calls the decision yet, so today the rules hold with
 * {@code AdministrationRules} as the only user; they bite as soon as a class of steps M3.30a to M3.32 judges a role,
 * or answers one of the three, around it. That they can fail is shown on planted test-only classes
 * ({@link AdministrationRulesViolationFixtures}), and that they are not vacuous by the positive controls (the decision
 * does use each).
 */
class AdministrationRulesArchitectureTest {

    private static final String GIVABLE_ROLES = GivableRoles.class.getName();
    private static final String ADMINISTRATION_RULES = AdministrationRules.class.getName();
    private static final String PROBLEMS = Problems.class.getName();
    private static final Set<String> FIXED_ANSWERS = Set.of("roleNotGivable", "adminAccountProtected", "lastAdmin");

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("gy.gov.moh.nphrl.labplatform");

    private static final JavaClasses PLANTED = new ClassFileImporter()
            .importClasses(
                    AdministrationRulesViolationFixtures.AnswersTheLastAdminItself.class,
                    AdministrationRulesViolationFixtures.ReferencesTheProtectedAccountAnswer.class,
                    AdministrationRulesViolationFixtures.JudgesGivableRolesItself.class,
                    AdministrationRulesViolationFixtures.ProblemForElsewhere.class);

    /** The three answers' problem types, written out here (code review of unit M3-U3a, round 1, finding 1). */
    private static final Set<String> FIXED_TYPES =
            Set.of("/problems/role-not-givable", "/problems/last-admin", "/problems/admin-account-protected");

    /**
     * The distinctive endings of the three types, matched with {@code contains} (confirm round, finding 4), so a type
     * written with another prefix, or folded by the compiler from a constant concatenation, is found too.
     */
    private static final Set<String> FIXED_ENDINGS =
            Set.of("role-not-givable", "admin-account-protected", "/last-admin");

    /**
     * The packages and classes the pure decision may depend on (code review of unit M3-U3a, round 1, finding 2): the
     * JDK, {@code Problems} and {@code ErrorResponseException}; and the two classes themselves with their nested types.
     */
    private static final String SPRING_ERROR_RESPONSE = "org.springframework.web.ErrorResponseException";

    @Test
    void onlyTheDecisionJudgesWhichRolesMayBeGiven() {
        assertThat(givableRolesUsedAround(PRODUCTION)).isEmpty();
    }

    /**
     * The nine constants of the three answers are private, so no class can build one of the 409s from its type, title or
     * detail; and no production class but {@code Problems} holds a string containing one of the three types'
     * distinctive endings (a compile-time constant or a literal is inlined, so only the class file's strings show it).
     * <b>The remaining limit:</b> a string assembled at run time from smaller parts (a run-time concatenation, whose
     * recipe holds the parts and not the whole; {@code String.join}; a value read from a file) is not seen; the
     * factory-call rule above still catches any reuse of the real answers.
     */
    @Test
    void theThreeAnswersCannotBeBuiltFromTheirPartsOutsideProblems() throws Exception {
        for (String field : List.of(
                "ROLE_NOT_GIVABLE_TYPE",
                "ROLE_NOT_GIVABLE_TITLE",
                "ROLE_NOT_GIVABLE_DETAIL",
                "LAST_ADMIN_TYPE",
                "LAST_ADMIN_TITLE",
                "LAST_ADMIN_DETAIL",
                "ADMIN_ACCOUNT_PROTECTED_TYPE",
                "ADMIN_ACCOUNT_PROTECTED_TITLE",
                "ADMIN_ACCOUNT_PROTECTED_DETAIL")) {
            assertThat(java.lang.reflect.Modifier.isPrivate(
                            Problems.class.getDeclaredField(field).getModifiers()))
                    .as(field)
                    .isTrue();
        }
        assertThat(typeLiteralsOutsideProblems(PRODUCTION)).isEmpty();
        assertThat(ClassFileStrings.literals(Problems.class))
                .as("positive control: Problems holds the three types")
                .containsAll(FIXED_TYPES);
    }

    /**
     * The decision stays pure (X46: "it reads nothing"; code review of unit M3-U3a, round 1, finding 2, and the confirm
     * round's finding 3): {@code AdministrationRules} and {@code GivableRoles}, nested types included, depend only on
     * {@code java.lang} (not {@code java.lang.reflect} or its other subpackages, and not {@code Thread}),
     * {@code java.util} (not {@code java.util.function}, {@code java.util.concurrent} or {@code java.util.stream}),
     * {@code java.net.URI}, {@code Problems}, {@code ErrorResponseException} and each other, so no repository, JDBC
     * client, access-context holder, bean, file, network client or functional parameter can reach it. What the two
     * classes use today: {@code Object}, {@code String}, records and enums, {@code Optional}, {@code List},
     * {@code Set}, {@code Collection}, {@code UUID}, {@code Objects}, {@code Iterator} (none of them a functional type:
     * the decision was rewritten without its two lambdas and its stream for this rule).
     */
    @Test
    void theDecisionDependsOnNothingButTheJdkTheAnswersAndItself() {
        assertThat(impureDependencies(PRODUCTION, Set.of(ADMINISTRATION_RULES, GIVABLE_ROLES)))
                .isEmpty();
        assertThat(PRODUCTION.stream().filter(javaClass -> belongsTo(javaClass, ADMINISTRATION_RULES)))
                .as("positive control: the decision and its nested types are imported")
                .hasSizeGreaterThan(5);
    }

    /** The purity rule fails on a planted class that keeps a JDBC client (test-only, evaluated with the same check). */
    @Test
    void thePurityRuleFailsOnAPlantedImpureDecision() {
        JavaClasses planted =
                new ClassFileImporter().importClasses(AdministrationRulesViolationFixtures.ImpureDecision.class);
        assertThat(impureDependencies(
                        planted, Set.of(AdministrationRulesViolationFixtures.ImpureDecision.class.getName())))
                .anyMatch(line -> line.contains("JdbcClient"));
    }

    /** The narrowed purity rule fails on a planted decision that takes a {@code Supplier} (confirm round, finding 3). */
    @Test
    void thePurityRuleFailsOnAPlantedDecisionWithAFunctionalParameter() {
        JavaClasses planted =
                new ClassFileImporter().importClasses(AdministrationRulesViolationFixtures.DecisionWithASupplier.class);
        assertThat(impureDependencies(
                        planted, Set.of(AdministrationRulesViolationFixtures.DecisionWithASupplier.class.getName())))
                .anyMatch(line -> line.contains("java.util.function.Supplier"));
    }

    /** The literal rule fails on a planted class that builds the role's refusal from its type string. */
    @Test
    void theLiteralRuleFailsOnAPlantedClassThatBuildsARefusalFromItsType() {
        JavaClasses planted = new ClassFileImporter()
                .importClasses(AdministrationRulesViolationFixtures.BuildsTheRoleRefusalFromItsType.class);
        assertThat(typeLiteralsOutsideProblems(planted))
                .anyMatch(line -> line.contains("BuildsTheRoleRefusalFromItsType")
                        && line.contains("/problems/role-not-givable"));
    }

    /** Every class other than {@code Problems} that holds one of the three type strings, with the string. */
    private static List<String> typeLiteralsOutsideProblems(JavaClasses classes) {
        List<String> violations = new ArrayList<>();
        for (JavaClass javaClass : classes) {
            if (javaClass.getName().equals(PROBLEMS)) {
                continue;
            }
            for (String literal : ClassFileStrings.literals(classFile(javaClass))) {
                if (FIXED_ENDINGS.stream().anyMatch(literal::contains)) {
                    violations.add(javaClass.getName() + " holds " + literal);
                }
            }
        }
        return violations;
    }

    /** The bytes of the class file ArchUnit imported {@code javaClass} from (never loads the class). */
    private static byte[] classFile(JavaClass javaClass) {
        URI uri = javaClass.getSource().orElseThrow().getUri();
        try (InputStream in = uri.toURL().openStream()) {
            return in.readAllBytes();
        } catch (IOException unreadable) {
            throw new UncheckedIOException("unreadable class file of " + javaClass.getName(), unreadable);
        }
    }

    /**
     * Every dependency of a class that belongs to one of {@code roots} (the root or a nested type of it) on anything
     * outside the JDK, {@code Problems}, {@code ErrorResponseException} and the roots.
     */
    private static List<String> impureDependencies(JavaClasses classes, Set<String> roots) {
        List<String> violations = new ArrayList<>();
        for (JavaClass javaClass : classes) {
            if (roots.stream().noneMatch(root -> belongsTo(javaClass, root))) {
                continue;
            }
            for (com.tngtech.archunit.core.domain.Dependency dependency : javaClass.getDirectDependenciesFromSelf()) {
                JavaClass target = dependency.getTargetClass().getBaseComponentType();
                String name = target.getName();
                boolean allowed = target.isPrimitive()
                        || allowedJdk(target)
                        || name.equals(PROBLEMS)
                        || name.equals(SPRING_ERROR_RESPONSE)
                        || roots.stream().anyMatch(root -> belongsTo(target, root));
                if (!allowed) {
                    violations.add(javaClass.getName() + " depends on " + name);
                }
            }
        }
        return violations;
    }

    /**
     * The JDK the decision may use: {@code java.lang} itself (not a subpackage such as {@code java.lang.reflect}, and
     * not {@code Thread}), {@code java.util} itself (not {@code java.util.function}, {@code concurrent} or
     * {@code stream}), and {@code java.net.URI}.
     */
    private static boolean allowedJdk(JavaClass target) {
        String packageName = target.getPackageName();
        String name = target.getName();
        if (packageName.equals("java.lang")) {
            return !name.equals("java.lang.Thread");
        }
        return packageName.equals("java.util") || name.equals("java.net.URI");
    }

    /** True if {@code javaClass} is {@code root} or one of its nested (or synthetic inner) types. */
    private static boolean belongsTo(JavaClass javaClass, String root) {
        return javaClass.getName().equals(root) || javaClass.getName().startsWith(root + "$");
    }

    @Test
    void onlyTheDecisionsProblemForBuildsTheThreeFixedAnswers() {
        assertThat(fixedAnswersBuiltAround(PRODUCTION)).isEmpty();
    }

    /** Not vacuous: the decision uses {@code GivableRoles}, and {@code problemFor} builds each of the three answers. */
    @Test
    void theDecisionDoesUseTheChecksAndBuildEachAnswer() {
        JavaClass rules = PRODUCTION.get(ADMINISTRATION_RULES);
        assertThat(rules.getAccessesFromSelf())
                .anyMatch(access -> access.getTargetOwner().getName().equals(GIVABLE_ROLES));
        for (String answer : FIXED_ANSWERS) {
            assertThat(rules.getAccessesFromSelf())
                    .as(answer)
                    .anyMatch(access -> access.getTargetOwner().getName().equals(PROBLEMS)
                            && access.getName().equals(answer)
                            && access.getOrigin().getName().equals("problemFor"));
        }
    }

    /**
     * The rules fail on classes that refuse around the decision: a direct call of {@code Problems.lastAdmin()}, a
     * method reference to {@code Problems.adminAccountProtected()}, a direct use of {@code GivableRoles}, and a method
     * named {@code problemFor} in another class.
     */
    @Test
    void theRulesFailOnPlantedClassesThatRefuseAroundTheDecision() {
        assertThat(fixedAnswersBuiltAround(PLANTED))
                .anyMatch(line -> line.contains("AnswersTheLastAdminItself") && line.contains("lastAdmin"))
                .anyMatch(line ->
                        line.contains("ReferencesTheProtectedAccountAnswer") && line.contains("adminAccountProtected"))
                .anyMatch(line -> line.contains("ProblemForElsewhere") && line.contains("roleNotGivable"));
        assertThat(givableRolesUsedAround(PLANTED))
                .anyMatch(line -> line.contains("JudgesGivableRolesItself") && line.contains("mayGive"));
    }

    /** Every access to {@code GivableRoles}' own members from a class other than the decision and itself. */
    private static List<String> givableRolesUsedAround(JavaClasses classes) {
        List<String> violations = new ArrayList<>();
        for (JavaClass javaClass : classes) {
            String name = javaClass.getName();
            if (name.equals(ADMINISTRATION_RULES) || name.equals(GIVABLE_ROLES)) {
                continue;
            }
            for (JavaAccess<?> access : javaClass.getAccessesFromSelf()) {
                if (access.getTargetOwner().getName().equals(GIVABLE_ROLES)) {
                    violations.add(describe(access));
                }
            }
        }
        return violations;
    }

    /** Every access to one of the three fixed answers from anywhere but {@code AdministrationRules.problemFor}. */
    private static List<String> fixedAnswersBuiltAround(JavaClasses classes) {
        List<String> violations = new ArrayList<>();
        for (JavaClass javaClass : classes) {
            for (JavaAccess<?> access : javaClass.getAccessesFromSelf()) {
                boolean fixedAnswer =
                        access.getTargetOwner().getName().equals(PROBLEMS) && FIXED_ANSWERS.contains(access.getName());
                boolean fromTheDecision = access.getOriginOwner().getName().equals(ADMINISTRATION_RULES)
                        && access.getOrigin().getName().equals("problemFor");
                if (fixedAnswer && !fromTheDecision) {
                    violations.add(describe(access));
                }
            }
        }
        return violations;
    }

    private static String describe(JavaAccess<?> access) {
        return access.getOriginOwner().getName() + "." + access.getOrigin().getName() + " -> "
                + access.getTargetOwner().getName() + "." + access.getName();
    }
}
