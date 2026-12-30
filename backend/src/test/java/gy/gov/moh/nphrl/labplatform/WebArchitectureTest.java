package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.core.domain.JavaConstructorReference;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.domain.JavaMethodReference;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import gy.gov.moh.nphrl.labplatform.testsupport.MainOutput;
import gy.gov.moh.nphrl.labplatformtest.web.WebFixtures;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ControllerAdvice;

/**
 * <b>These rules guard against oversight, not against intent.</b> They read what the code declares and calls; code
 * written to hide a parser from them (reflection, method handles, a helper class elsewhere) is a matter for review.
 *
 * <p>Every way into a controller goes through the reader (plan M2.17, Amendment 25; deferred item 51). The PostgreSQL
 * driver can store an extreme decimal as another number; {@code JsonRequestReader} refuses such numbers, so every
 * request value must reach the application through it or as a checked {@code String}. Four rules, over the main
 * classes:
 *
 * <ol>
 *   <li><b>The positive rule.</b> Every parameter of every request-mapped declaration of a {@code @Controller} (and
 *       so {@code @RestController}) class is exactly one of: the raw body as an {@link InputStream};
 *       {@code HttpServletResponse}; a {@code String} with exactly one of {@code @PathVariable}, {@code @RequestParam},
 *       {@code @RequestHeader}. (Until main-application plan M3.11 a {@code Jwt} annotated
 *       {@code @AuthenticationPrincipal} was allowed too; its only user, {@code MeController}, no longer takes it.)
 *       <ul>
 *         <li>Every declaration of the class's whole hierarchy is scanned ({@code getAllMethods}).
 *         <li>A declaration is request-mapped if {@code @RequestMapping} stands on it, directly or as a
 *             meta-annotation, or on a declaration it overrides.
 *         <li>A parameter's annotations are the union over the declaration and the declarations it overrides.
 *         <li>"Overrides" means the same name and the same erased parameter types, in a supertype. Spring also links
 *             an override through resolved type variables; this does not, and misses no escape by it (a type
 *             variable is none of the allowed forms; plan M2.17).
 *       </ul>
 *   <li><b>No exchange annotation</b> ({@code @HttpExchange}, directly or as a meta-annotation) on a web class, its
 *       supertypes or any declaration of its hierarchy: Spring 7 maps those too, so they are forbidden here.
 *   <li><b>No binding hook</b> ({@code @ModelAttribute}, {@code @InitBinder}) on any declaration of a controller's or a
 *       controller advice's hierarchy.
 *   <li><b>No decimal parsed outside the reader</b> in a controller or a controller advice: no {@code BigDecimal}
 *       constructor or {@code valueOf}, no {@code Double}/{@code Float} parsing or construction, no method of
 *       {@code NumberFormat} (a {@code DecimalFormat}, a {@code ChoiceFormat} or any other subclass), no
 *       {@code parseObject} of a {@code java.text.Format}, no {@code MessageFormat.parse}, no {@code Scanner} decimal
 *       reader, no Spring {@code NumberUtils.parseNumber} ({@link #PARSERS}). Each entry is matched by TYPE, not by
 *       name: a call whose target is the listed class or any subclass of it (code review of M2-U7, round 2). Read as
 *       calls and as method and constructor references ({@code BigDecimal::new}, {@code Double::valueOf}), in the code
 *       of the class, of every supertype that is the application's own code (an interface's default methods
 *       included), and of every class enclosed in any of these (member, local and anonymous classes). A lambda's body
 *       is a method of the class that holds it, so it is read with that class (round 1, findings 1 and 2).
 * </ol>
 *
 * <p><b>What the rules read</b> (code review of M2-U7, round 2, finding 1). Every class of the main OUTPUT FOLDER, in
 * every package ({@link MainOutput#importAll}): ArchUnit records the code only of the classes it imports, and an import
 * by package left out a supertype from another package, whose parsing code was then never read. Which supertype is
 * ours is decided by where it was loaded from (a folder, not a jar; {@link MainOutput#isOwnCode}), not by its name. And
 * the rule fails closed: a supertype that is our own code but is not in the import is a finding in itself ("not
 * imported, so its code cannot be read"), so an import that is not whole can no longer pass in silence. The planted
 * controllers are judged the same way: the whole fixture tree ({@code gy.gov.moh.nphrl.labplatformtest}) is imported,
 * and each controller is judged within it ({@link #findingsFor}).
 *
 * <p><b>Which classes are controllers and advice.</b> A class is one if it, a superclass or an interface carries
 * {@code @Controller} or {@code @ControllerAdvice}, directly or as a meta-annotation: Spring's own search
 * ({@code AnnotatedElementUtils} with the type hierarchy, as {@code RequestMappingHandlerMapping.isHandler} uses), so an
 * unannotated subclass of a controller, registered as a bean, is read too. The rules read every such class of the
 * import by themselves, so a new controller needs no list. That the rules' own test agrees with Spring's is checked
 * against an independent look: every class file of the main output, loaded and asked with Spring's
 * {@code AnnotatedElementUtils} ({@link #theRulesReadEveryControllerAndAdviceOfTheMainOutput}).
 *
 * <p><b>Decided by names, by design</b> (each looked at for round 2): the binding annotations are read directly, not as
 * meta-annotations, because their own targets forbid that use ({@code @RequestParam}, {@code @PathVariable},
 * {@code @RequestHeader}, {@code @RequestBody}, {@code @ModelAttribute}, {@code @InitBinder} target parameters or
 * methods only); a parameter that carries a composed {@code @AuthenticationPrincipal} is refused, not let through. The
 * family of a declaration is matched by name and erased parameter types (see {@link #family}). Today's advice is pinned
 * by its full name.
 *
 * <p><b>Outside the rule</b> (privacy review of M2-U7 and M2-U6, note U7-2). The rule is about how a request's values
 * are bound to annotated controllers, not about what a controller returns or logs. It does not see:
 * <ul>
 *   <li>functional endpoints ({@code RouterFunction} beans), and the controllers of libraries (Spring Boot's error
 *       controller, a documentation library's): they are not in the main output;
 *   <li>the parameters of {@code @ExceptionHandler} methods;
 *   <li>a request read inside a method body ({@code RequestContextHolder}, {@code getParameter}), or a servlet or filter
 *       registered directly;
 *   <li>a {@code String} parameter turned into a decimal in a service: rule 4 reads only controllers and advice;
 *   <li>the same in any other class a controller calls, even in the same package: a static helper, another class's
 *       record constructor, a converter;
 *   <li>a decimal made by an API the list does not name: a JSON reader other than {@code JsonRequestReader} (a
 *       {@code JsonMapper} given the {@code String}), Spring's {@code ConversionService}, {@code DataBinder} or a
 *       {@code Formatter}/{@code Parser}, {@code BigInteger} (whole numbers, which the driver stores as they are), a
 *       library outside Spring and the JDK, reflection or method handles;
 *   <li>a {@code String} only reformatted ({@code String.format}, concatenation): no number is made, so nothing is
 *       stored differently.
 * </ul>
 * None holds a request value today. A returned or logged value is governed by the log masking and the problem-details
 * handler, not by this rule.
 */
class WebArchitectureTest {

    private static final String REQUEST_MAPPING = "org.springframework.web.bind.annotation.RequestMapping";
    private static final String CONTROLLER = "org.springframework.stereotype.Controller";
    private static final String CONTROLLER_ADVICE = "org.springframework.web.bind.annotation.ControllerAdvice";
    private static final String HTTP_EXCHANGE = "org.springframework.web.service.annotation.HttpExchange";
    private static final String MODEL_ATTRIBUTE = "org.springframework.web.bind.annotation.ModelAttribute";
    private static final String INIT_BINDER = "org.springframework.web.bind.annotation.InitBinder";
    private static final String BINDING_PACKAGE = "org.springframework.web.bind.annotation";
    private static final String AUTHENTICATION_PRINCIPAL =
            "org.springframework.security.core.annotation.AuthenticationPrincipal";
    private static final String PATH_VARIABLE = BINDING_PACKAGE + ".PathVariable";
    private static final String REQUEST_PARAM = BINDING_PACKAGE + ".RequestParam";
    private static final String REQUEST_HEADER = BINDING_PACKAGE + ".RequestHeader";
    private static final String RESPONSE = "jakarta.servlet.http.HttpServletResponse";

    /** What every parameter, exchange and hook finding ends with: the way that is allowed. */
    private static final String ADVICE = " (take an InputStream read by JsonRequestReader, or a String with"
            + " @PathVariable, @RequestParam or @RequestHeader; plan M2.17)";

    /** Every class of the main output folder, in every package (round 2, finding 1). */
    private static final JavaClasses PRODUCTION = MainOutput.importAll();

    private static final String FIXTURE_TREE = "gy.gov.moh.nphrl.labplatformtest";

    /**
     * The whole planted tree, as the production import holds the whole application: a planted controller is judged
     * with every supertype and enclosed class it has, whatever their package (the lesson of {@code 7e9ff89d}: ArchUnit
     * records no code for a class it only resolves).
     */
    private static final JavaClasses FIXTURES = new ClassFileImporter().importPackages(FIXTURE_TREE);

    // ==== Today's code ====

    @Test
    void todaysControllersMeetEveryRule() {
        assertThat(findings(PRODUCTION)).isEmpty();
    }

    /** The control: the rules really look at today's controllers and advice, so a rule that matched nothing fails. */
    @Test
    void theAllowedFormsAndTheAdviceAreFound() {
        Map<String, Integer> forms = allowedForms(PRODUCTION);

        assertThat(forms)
                .as("each allowed form is found in today's controllers; a new form is added only after review"
                        + " (plan M2.17)")
                .containsKeys(
                        "InputStream",
                        "HttpServletResponse",
                        "String @PathVariable",
                        "String @RequestParam",
                        "String @RequestHeader");
        assertThat(PRODUCTION.stream().filter(WebArchitectureTest::isAdvice).map(JavaClass::getName))
                .as("today's controller advice, by full name; a new advice is added here after review of its hooks"
                        + " (plan M2.17)")
                .containsExactly("gy.gov.moh.nphrl.labplatform.shared.internal.ApiExceptionHandler");
    }

    /**
     * The scan is whole (code review of M2-U7, round 1, finding 3, in part). Not a list of controllers: the rules read
     * every controller of the import by themselves, so a list would only turn red at every ordinary new endpoint. What
     * this checks instead is that no controller or advice escapes the import or the rules' own test: the classes the
     * rules read equal those Spring itself treats as controllers or advice among EVERY class file of the main output,
     * found by a walk of the folder, loaded without initialising and asked with {@code AnnotatedElementUtils}. A class
     * outside the application's packages, an import that misses a package, or a rule's test that reads only the class's
     * own annotations would each make the two differ.
     */
    @Test
    void theRulesReadEveryControllerAndAdviceOfTheMainOutput() {
        Set<String> read = new TreeSet<>();
        for (JavaClass type : PRODUCTION) {
            if (isController(type) || isAdvice(type)) {
                read.add(type.getName());
            }
        }
        Set<String> spring = springWebClasses(MainOutput.classNames());

        assertThat(spring)
                .as("the independent look finds today's controllers and advice")
                .contains(
                        "gy.gov.moh.nphrl.labplatform.results.internal.ResultController",
                        "gy.gov.moh.nphrl.labplatform.shared.internal.ApiExceptionHandler");
        assertThat(read)
                .as(
                        "the classes the web rules read must be exactly those Spring treats as controllers or advice in the"
                                + " main output; a class only Spring sees escapes the rules: make it visible to them (plan M2.17)")
                .isEqualTo(spring);
    }

    /** Of the classes named, those Spring treats as a controller or a controller advice, by their full names. */
    static Set<String> springWebClasses(List<String> names) {
        Set<String> found = new TreeSet<>();
        for (String name : names) {
            Class<?> type = MainOutput.load(name);
            if (AnnotatedElementUtils.hasAnnotation(type, Controller.class)
                    || AnnotatedElementUtils.hasAnnotation(type, ControllerAdvice.class)) {
                found.add(name);
            }
        }
        return found;
    }

    // ==== The planted controllers ====

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            classes = {
                WebFixtures.UnannotatedDecimal.class,
                WebFixtures.UnannotatedRecord.class,
                WebFixtures.ListOfDecimals.class,
                WebFixtures.OptionalDecimal.class,
                WebFixtures.BodyBound.class,
                WebFixtures.ModelAttributeParameter.class,
                WebFixtures.RequestPartParameter.class,
                WebFixtures.Entities.class,
                WebFixtures.Multipart.class,
                WebFixtures.PathDouble.class,
                WebFixtures.ComposedMapping.class,
                WebFixtures.InheritedMapping.class,
                WebFixtures.OverrideAddsBody.class,
                WebFixtures.UnmappedModelAttribute.class,
                WebFixtures.InitBinderMethod.class,
                WebFixtures.AdviceWithModelAttribute.class,
                WebFixtures.AdviceWithInitBinder.class,
                WebFixtures.InheritedModelAttribute.class,
                WebFixtures.OverriddenModelAttribute.class,
                WebFixtures.OverriddenInitBinder.class,
                WebFixtures.ExchangeMethod.class,
                WebFixtures.ExchangeClass.class,
                WebFixtures.InheritedExchange.class,
                WebFixtures.ParsesWithBigDecimal.class,
                WebFixtures.ParsesWithDoubleValueOf.class,
                WebFixtures.ParsesWithFloatValueOf.class,
                WebFixtures.ParsesWithNumberFormat.class,
                WebFixtures.ParsesInAnInheritedMethod.class,
                WebFixtures.ParsesWithAConstructorReference.class,
                WebFixtures.ParsesWithAMethodReference.class,
                WebFixtures.ParsesInALambda.class,
                WebFixtures.ParsesInADefaultMethod.class,
                WebFixtures.ParsesInAnAnonymousClass.class,
                WebFixtures.UnannotatedSubclassOfAController.class,
                WebFixtures.ParsesInAnInterfaceOfAnotherPackage.class,
                WebFixtures.ParsesWithChoiceFormat.class,
                WebFixtures.ParsesWithFormatParseObject.class,
                WebFixtures.ParsesWithMessageFormat.class,
                WebFixtures.ParsesWithSpringNumberUtils.class
            })
    void aPlantedWayAroundTheReaderIsRefused(Class<?> fixture) {
        assertThat(findingsFor(fixture, FIXTURES)).as(fixture.getSimpleName()).isNotEmpty();
    }

    /**
     * Round 2, finding 1: a controller of the scanned package whose interface, in ANOTHER package, has a mapped default
     * method that constructs a {@code BigDecimal}. Imported as production now imports (every class), the parser is
     * refused. Imported as an import by package would hold it (the controller without its interface), the rule fails
     * closed: the interface is our own code that was not imported. Throughout, the controller comparison of
     * {@link #theRulesReadEveryControllerAndAdviceOfTheMainOutput} passes: the rules and Spring both see the controller.
     */
    @Test
    void aParserInheritedFromAnotherPackageIsRefusedWhileTheControllerComparisonPasses() {
        Class<?> fixture = WebFixtures.ParsesInAnInterfaceOfAnotherPackage.class;
        String outside = "gy.gov.moh.nphrl.labplatformtest.elsewhere.DecimalRoutes";

        assertThat(findingsFor(fixture, FIXTURES))
                .as("imported whole: the interface's parser is read")
                .anyMatch(finding -> finding.contains("DecimalRoutes constructs java.math.BigDecimal"));
        assertThat(findingsFor(fixture, new ClassFileImporter().importClasses(fixture)))
                .as("imported without its interface: refused, as code that cannot be read")
                .anyMatch(finding -> finding.contains(outside) && finding.contains("not imported"));

        JavaClass controller = FIXTURES.get(fixture);
        assertThat(isController(controller)).as("the rules see a controller").isTrue();
        assertThat(springWebClasses(List.of(fixture.getName())))
                .as("Spring sees the same controller")
                .containsExactly(fixture.getName());
        assertThat(controller.getAllRawInterfaces().stream().map(JavaClass::getName))
                .as("the interface really is in another package")
                .contains(outside);
    }

    /** The positive controls for the union of parameter annotations: the {@code @RequestParam} is on an ancestor. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(
            classes = {
                WebFixtures.MappedOverrideOfInterface.class,
                WebFixtures.MappedOverrideOfSuperclass.class,
                WebFixtures.AllowedForms.class
            })
    void anAllowedControllerIsAccepted(Class<?> fixture) {
        assertThat(findingsFor(fixture, FIXTURES)).as(fixture.getSimpleName()).isEmpty();
    }

    /** The fixture tree is imported whole: each fixture's supertypes and enclosed classes are in it with their code. */
    @Test
    void theFixtureTreeHoldsEveryFixtureWithItsSupertypes() {
        for (Class<?> type : WebFixtures.class.getDeclaredClasses()) {
            assertThat(FIXTURES.contain(type.getName())).as(type.getName()).isTrue();
        }
        assertThat(FIXTURES.contain("gy.gov.moh.nphrl.labplatformtest.elsewhere.DecimalRoutes"))
                .isTrue();
    }

    // ==== The rules ====

    /** Every break of the four rules, one line each, for the web classes among {@code classes}. */
    static List<String> findings(JavaClasses classes) {
        List<String> findings = new ArrayList<>();
        for (JavaClass type : classes) {
            findings.addAll(findingsOf(type, classes));
        }
        return findings;
    }

    /** The findings for one planted class, judged within {@code classes} as production judges each controller. */
    static List<String> findingsFor(Class<?> fixture, JavaClasses classes) {
        assertThat(classes.contain(fixture.getName()))
                .as(fixture.getName() + " is in the import")
                .isTrue();
        return findingsOf(classes.get(fixture), classes);
    }

    private static List<String> findingsOf(JavaClass type, JavaClasses classes) {
        List<String> findings = new ArrayList<>();
        if (isController(type)) {
            findings.addAll(parameterFindings(type));
        }
        if (isController(type) || isAdvice(type)) {
            findings.addAll(exchangeFindings(type));
            findings.addAll(hookFindings(type));
            findings.addAll(parsingFindings(type, classes));
        }
        return findings;
    }

    static boolean isController(JavaClass type) {
        return inHierarchy(type, CONTROLLER);
    }

    static boolean isAdvice(JavaClass type) {
        return inHierarchy(type, CONTROLLER_ADVICE);
    }

    /**
     * Whether the class, a superclass or an interface carries {@code annotation}, directly or as a meta-annotation: the
     * type hierarchy Spring searches for {@code @Controller} ({@code RequestMappingHandlerMapping.isHandler}) and
     * {@code @ControllerAdvice}.
     */
    private static boolean inHierarchy(JavaClass type, String annotation) {
        List<JavaClass> types = new ArrayList<>();
        types.add(type);
        types.addAll(type.getAllRawSuperclasses());
        types.addAll(type.getAllRawInterfaces());
        return types.stream()
                .anyMatch(member -> member.isAnnotatedWith(annotation) || member.isMetaAnnotatedWith(annotation));
    }

    /** Every declaration of the class's whole hierarchy: the class, its superclasses and its interfaces. */
    static Set<JavaMethod> declarations(JavaClass type) {
        return type.getAllMethods();
    }

    /**
     * {@code method} and the declarations it overrides: those of the hierarchy (always the whole of it, from
     * {@code getAllMethods}, whichever declarations are scanned) with the same name and the same erased parameter
     * types, declared by a supertype of {@code method}'s own class. Spring takes a parameter's annotations from
     * these, and maps an override whose overridden declaration is mapped.
     */
    static List<JavaMethod> family(JavaClass type, JavaMethod method) {
        List<String> parameters = erased(method);
        JavaClass owner = method.getOwner();
        return type.getAllMethods().stream()
                .filter(other -> other.equals(method)
                        || (other.getName().equals(method.getName())
                                && erased(other).equals(parameters)
                                && !other.getOwner().equals(owner)
                                && owner.isAssignableTo(other.getOwner().getName())))
                .toList();
    }

    private static List<String> erased(JavaMethod method) {
        return method.getRawParameterTypes().stream().map(JavaClass::getName).toList();
    }

    static boolean mapped(JavaClass type, JavaMethod method) {
        return family(type, method).stream()
                .anyMatch(member ->
                        member.isAnnotatedWith(REQUEST_MAPPING) || member.isMetaAnnotatedWith(REQUEST_MAPPING));
    }

    /** The binding annotations (and {@code @AuthenticationPrincipal}) of parameter {@code index}, over the family. */
    static Set<String> parameterAnnotations(JavaClass type, JavaMethod method, int index) {
        Set<String> names = new TreeSet<>();
        for (JavaMethod member : family(type, method)) {
            JavaParameter parameter = member.getParameters().get(index);
            for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
                String name = annotation.getRawType().getName();
                if (name.startsWith(BINDING_PACKAGE + ".") || name.equals(AUTHENTICATION_PRINCIPAL)) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    /** The allowed form of a parameter, or null if it has none. */
    static String allowedForm(String type, Set<String> annotations) {
        if (type.equals(InputStream.class.getName()) && annotations.isEmpty()) {
            return "InputStream";
        }
        if (type.equals(RESPONSE) && annotations.isEmpty()) {
            return "HttpServletResponse";
        }
        // Main-application plan M3.11: "Jwt @AuthenticationPrincipal" is no longer an allowed form. Its only user,
        // MeController, now reads the user from the access context the request filter opened (for a token and a
        // session alike), so the form is withdrawn rather than left allowed and unused (stricter).
        if (type.equals(String.class.getName()) && annotations.size() == 1) {
            String annotation = annotations.iterator().next();
            if (annotation.equals(PATH_VARIABLE)
                    || annotation.equals(REQUEST_PARAM)
                    || annotation.equals(REQUEST_HEADER)) {
                return "String @" + annotation.substring(annotation.lastIndexOf('.') + 1);
            }
        }
        return null;
    }

    private static List<String> parameterFindings(JavaClass type) {
        List<String> findings = new ArrayList<>();
        for (JavaMethod method : declarations(type)) {
            if (!mapped(type, method)) {
                continue;
            }
            List<JavaClass> parameters = method.getRawParameterTypes();
            for (int i = 0; i < parameters.size(); i++) {
                Set<String> annotations = parameterAnnotations(type, method, i);
                if (allowedForm(parameters.get(i).getName(), annotations) == null) {
                    findings.add(type.getName() + ": " + method.getFullName() + ", parameter " + i + " ("
                            + parameters.get(i).getName() + " " + annotations + ") is not an allowed form" + ADVICE);
                }
            }
        }
        return findings;
    }

    /** How often each allowed form is found, over the controllers among {@code classes}. */
    static Map<String, Integer> allowedForms(JavaClasses classes) {
        Map<String, Integer> forms = new TreeMap<>();
        for (JavaClass type : classes) {
            if (!isController(type)) {
                continue;
            }
            for (JavaMethod method : type.getMethods()) {
                if (!mapped(type, method)) {
                    continue;
                }
                List<JavaClass> parameters = method.getRawParameterTypes();
                for (int i = 0; i < parameters.size(); i++) {
                    String form = allowedForm(parameters.get(i).getName(), parameterAnnotations(type, method, i));
                    if (form != null) {
                        forms.merge(form, 1, Integer::sum);
                    }
                }
            }
        }
        return forms;
    }

    private static List<String> exchangeFindings(JavaClass type) {
        List<String> findings = new ArrayList<>();
        Set<JavaClass> types = new LinkedHashSet<>();
        types.add(type);
        types.addAll(type.getAllRawSuperclasses());
        types.addAll(type.getAllRawInterfaces());
        for (JavaClass member : types) {
            if (member.isAnnotatedWith(HTTP_EXCHANGE) || member.isMetaAnnotatedWith(HTTP_EXCHANGE)) {
                findings.add(type.getName() + ": " + member.getName()
                        + " carries an exchange annotation; use @RequestMapping or its shortcuts" + ADVICE);
            }
        }
        for (JavaMethod method : declarations(type)) {
            if (method.isAnnotatedWith(HTTP_EXCHANGE) || method.isMetaAnnotatedWith(HTTP_EXCHANGE)) {
                findings.add(type.getName() + ": " + method.getFullName()
                        + " carries an exchange annotation; use @RequestMapping or its shortcuts" + ADVICE);
            }
        }
        return findings;
    }

    private static List<String> hookFindings(JavaClass type) {
        List<String> findings = new ArrayList<>();
        for (JavaMethod method : declarations(type)) {
            if (method.isAnnotatedWith(MODEL_ATTRIBUTE) || method.isAnnotatedWith(INIT_BINDER)) {
                findings.add(type.getName() + ": " + method.getFullName()
                        + " is a binding hook; remove it and read the value in the handler" + ADVICE);
            }
        }
        return findings;
    }

    /**
     * The decimal parsers the parsing rule names, as {@code owner#name}; {@code *} for every method of the owner. The
     * owner is matched by type: the listed class or any subclass of it (round 2), so a {@code ChoiceFormat} is a
     * {@code NumberFormat}, and a subclass of {@code BigDecimal} is a {@code BigDecimal}.
     */
    static final Set<String> PARSERS = Set.of(
            "java.math.BigDecimal#<init>",
            "java.math.BigDecimal#valueOf",
            "java.lang.Double#parseDouble",
            "java.lang.Double#valueOf",
            "java.lang.Double#<init>",
            "java.lang.Float#parseFloat",
            "java.lang.Float#valueOf",
            "java.lang.Float#<init>",
            "java.text.NumberFormat#*",
            "java.text.DecimalFormat#*",
            "java.text.Format#parseObject",
            "java.text.MessageFormat#parse",
            "java.util.Scanner#nextBigDecimal",
            "java.util.Scanner#nextDouble",
            "java.util.Scanner#nextFloat",
            "org.springframework.util.NumberUtils#parseNumber");

    /** Whether a call of {@code name} on {@code owner} is one of {@link #PARSERS}: by the owner's type, not its name. */
    static boolean parser(String owner, String name) {
        for (String entry : PARSERS) {
            String listedOwner = entry.substring(0, entry.indexOf('#'));
            String listedName = entry.substring(entry.indexOf('#') + 1);
            if ((listedName.equals("*") || listedName.equals(name)) && isA(owner, listedOwner)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the class named {@code owner} is {@code listed} or a subtype of it, by the loaded classes. */
    private static boolean isA(String owner, String listed) {
        if (owner.equals(listed)) {
            return true;
        }
        try {
            ClassLoader loader = WebArchitectureTest.class.getClassLoader();
            return Class.forName(listed, false, loader).isAssignableFrom(Class.forName(owner, false, loader));
        } catch (ClassNotFoundException | LinkageError unloadable) {
            return false;
        }
    }

    /** The code a controller runs ({@link #code}), and its supertypes that are our own code but were not imported. */
    record Code(List<JavaClass> read, List<String> notImported) {}

    /**
     * The code a controller runs: the class, every supertype (superclasses, second reader of M2-U7, finding 4; and
     * interfaces, round 1, finding 2: default methods) that is in the import, and every class of {@code classes}
     * enclosed in one of these (member, local and anonymous classes). A supertype that is NOT in the import is a
     * library's (its code is not judged here: {@code ApiExceptionHandler} extends Spring's
     * {@code ResponseEntityExceptionHandler}) unless it is our own code ({@link MainOutput#isOwnCode}): then the import
     * was not whole, and it is listed as not imported, which the rule refuses (round 2, finding 1). Ours is decided by
     * where a class was loaded from, never by its name.
     */
    static Code code(JavaClass type, JavaClasses classes) {
        List<JavaClass> own = new ArrayList<>();
        List<String> notImported = new ArrayList<>();
        own.add(type);
        List<JavaClass> supertypes = new ArrayList<>(type.getAllRawSuperclasses());
        supertypes.addAll(type.getAllRawInterfaces());
        for (JavaClass supertype : supertypes) {
            if (classes.contain(supertype.getName())) {
                own.add(classes.get(supertype.getName()));
            } else if (MainOutput.isOwnCode(supertype.getName())) {
                notImported.add(supertype.getName());
            }
        }
        List<JavaClass> code = new ArrayList<>(own);
        for (JavaClass candidate : classes) {
            if (!code.contains(candidate) && own.stream().anyMatch(outer -> enclosedIn(candidate, outer))) {
                code.add(candidate);
            }
        }
        return new Code(code, notImported);
    }

    /** Whether {@code inner}'s chain of enclosing classes reaches {@code outer}. */
    private static boolean enclosedIn(JavaClass inner, JavaClass outer) {
        for (JavaClass enclosing = inner.getEnclosingClass().orElse(null);
                enclosing != null;
                enclosing = enclosing.getEnclosingClass().orElse(null)) {
            if (enclosing.getName().equals(outer.getName())) {
                return true;
            }
        }
        return false;
    }

    /**
     * The decimal parsers {@link #code} reaches: calls, and method and constructor references (code review, round 1,
     * finding 1: {@code BigDecimal::new} and {@code Double::valueOf} are references, not calls, for ArchUnit).
     */
    private static List<String> parsingFindings(JavaClass type, JavaClasses classes) {
        List<String> findings = new ArrayList<>();
        Code code = code(type, classes);
        for (String supertype : code.notImported()) {
            findings.add(type.getName() + ": its supertype " + supertype + " is the application's own code but was not"
                    + " imported, so its code cannot be read; import the whole main output (plan M2.17)");
        }
        for (JavaClass owner : code.read()) {
            for (JavaMethodCall call : owner.getMethodCallsFromSelf()) {
                if (parser(call.getTargetOwner().getName(), call.getName())) {
                    findings.add(type.getName() + ": " + owner.getSimpleName() + " calls "
                            + call.getTargetOwner().getName() + "." + call.getName() + PARSING_ADVICE);
                }
            }
            for (JavaConstructorCall call : owner.getConstructorCallsFromSelf()) {
                if (parser(call.getTargetOwner().getName(), "<init>")) {
                    findings.add(type.getName() + ": " + owner.getSimpleName() + " constructs "
                            + call.getTargetOwner().getName() + PARSING_ADVICE);
                }
            }
            for (JavaMethodReference reference : owner.getMethodReferencesFromSelf()) {
                if (parser(reference.getTargetOwner().getName(), reference.getName())) {
                    findings.add(type.getName() + ": " + owner.getSimpleName() + " refers to "
                            + reference.getTargetOwner().getName() + "::" + reference.getName() + PARSING_ADVICE);
                }
            }
            for (JavaConstructorReference reference : owner.getConstructorReferencesFromSelf()) {
                if (parser(reference.getTargetOwner().getName(), "<init>")) {
                    findings.add(type.getName() + ": " + owner.getSimpleName() + " refers to "
                            + reference.getTargetOwner().getName() + "::new" + PARSING_ADVICE);
                }
            }
        }
        return findings;
    }

    private static final String PARSING_ADVICE =
            "; a decimal is read only by JsonRequestReader, from the body (plan M2.17)";
}
