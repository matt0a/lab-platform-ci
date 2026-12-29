package gy.gov.moh.nphrl.labplatformtest.web;

import java.io.InputStream;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.BigDecimal;
import java.text.ChoiceFormat;
import java.text.Format;
import java.text.MessageFormat;
import java.text.NumberFormat;
import java.text.ParseException;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.HttpEntity;
import org.springframework.http.RequestEntity;
import org.springframework.util.NumberUtils;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Planted controllers for {@code WebArchitectureTest} (plan M2.17, Amendment 25): each must be refused by the web rules,
 * except the positive controls. Never instantiated; they are read as classes by ArchUnit.
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and every
 * class nested in it out of a test's component scan, and {@code TestSourceStereotypesTest} accepts them (second reader
 * of M2-U7, finding 1). It is also in a package outside the application's scan ({@code gy.gov.moh.nphrl.labplatform}),
 * and nothing imports it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class WebFixtures {

    private WebFixtures() {}

    // ---- parameters a mapped method may not have ----

    @RestController
    public static class UnannotatedDecimal {
        @GetMapping("/x")
        public String read(BigDecimal value) {
            return "";
        }
    }

    public record Form(String code) {}

    @RestController
    public static class UnannotatedRecord {
        @GetMapping("/x")
        public String read(Form form) {
            return "";
        }
    }

    @RestController
    public static class ListOfDecimals {
        @GetMapping("/x")
        public String read(@RequestParam List<BigDecimal> values) {
            return "";
        }
    }

    @RestController
    public static class OptionalDecimal {
        @GetMapping("/x")
        public String read(@RequestParam Optional<BigDecimal> value) {
            return "";
        }
    }

    @RestController
    public static class BodyBound {
        @GetMapping("/x")
        public String read(@RequestBody String body) {
            return "";
        }
    }

    @RestController
    public static class ModelAttributeParameter {
        @GetMapping("/x")
        public String read(@ModelAttribute Form form) {
            return "";
        }
    }

    @RestController
    public static class RequestPartParameter {
        @GetMapping("/x")
        public String read(@RequestPart("p") String part) {
            return "";
        }
    }

    @RestController
    public static class Entities {
        @GetMapping("/x")
        public String read(HttpEntity<String> entity) {
            return "";
        }

        @GetMapping("/y")
        public String readAgain(RequestEntity<String> entity) {
            return "";
        }
    }

    @RestController
    public static class Multipart {
        @GetMapping("/x")
        public String read(@RequestParam MultipartFile file) {
            return "";
        }
    }

    @RestController
    public static class PathDouble {
        @GetMapping("/x/{v}")
        public String read(@PathVariable double v) {
            return "";
        }
    }

    // ---- what makes a declaration request-mapped ----

    /** A composed mapping: {@code @RequestMapping} targets types and methods, so it may annotate an annotation type. */
    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    @RequestMapping(method = RequestMethod.GET)
    public @interface InventedGet {}

    @RestController
    public static class ComposedMapping {
        @InventedGet
        public String read(@RequestParam BigDecimal value) {
            return "";
        }
    }

    public abstract static class MappedBase {
        @GetMapping("/x")
        public String read(@RequestParam BigDecimal value) {
            return "";
        }
    }

    /** Inherits a mapped method with a decimal parameter, not overridden. */
    @RestController
    public static class InheritedMapping extends MappedBase {}

    public interface HeaderMapping {
        @GetMapping("/x")
        String read(@RequestHeader("h") String h);
    }

    /**
     * Overrides an interface's mapped method, adding {@code @RequestBody} with no mapping of its own: Spring maps the
     * override, and its body resolver comes before the header resolver.
     */
    @RestController
    public static class OverrideAddsBody implements HeaderMapping {
        @Override
        public String read(@RequestBody String h) {
            return "";
        }
    }

    // ---- positive controls for the union of parameter annotations (must be ACCEPTED) ----

    public interface ParameterOnInterface {
        String read(@RequestParam("v") String v);
    }

    @RestController
    public static class MappedOverrideOfInterface implements ParameterOnInterface {
        @Override
        @GetMapping("/x")
        public String read(String v) {
            return "";
        }
    }

    public abstract static class ParameterOnSuperclass {
        public abstract String read(@RequestParam("v") String v);
    }

    @RestController
    public static class MappedOverrideOfSuperclass extends ParameterOnSuperclass {
        @Override
        @GetMapping("/x")
        public String read(String v) {
            return "";
        }
    }

    // ---- binding hooks ----

    @RestController
    public static class UnmappedModelAttribute {
        @ModelAttribute
        public void prepare(@RequestParam BigDecimal value) {}

        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return "";
        }
    }

    @RestController
    public static class InitBinderMethod {
        @InitBinder
        public void init(WebDataBinder binder) {}
    }

    @ControllerAdvice
    public static class AdviceWithModelAttribute {
        @ModelAttribute
        public void prepare() {}
    }

    @ControllerAdvice
    public static class AdviceWithInitBinder {
        @InitBinder
        public void init(WebDataBinder binder) {}
    }

    public abstract static class ModelAttributeBase {
        @ModelAttribute
        public void prepare() {}
    }

    /** Inherits a {@code @ModelAttribute} method, not overridden. */
    @RestController
    public static class InheritedModelAttribute extends ModelAttributeBase {}

    public abstract static class OverriddenModelAttributeBase {
        @ModelAttribute
        public void prepare() {}
    }

    @RestController
    public static class OverriddenModelAttribute extends OverriddenModelAttributeBase {
        @Override
        public void prepare() {}
    }

    public interface InitBinderInterface {
        @InitBinder
        void init(WebDataBinder binder);
    }

    @RestController
    public static class OverriddenInitBinder implements InitBinderInterface {
        @Override
        public void init(WebDataBinder binder) {}
    }

    // ---- the exchange annotations ----

    @RestController
    public static class ExchangeMethod {
        @GetExchange("/x")
        public String read(@RequestParam BigDecimal value) {
            return "";
        }
    }

    @RestController
    @HttpExchange("/base")
    public static class ExchangeClass {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return "";
        }
    }

    public interface ExchangeInterface {
        @GetExchange("/x")
        String read(@RequestParam BigDecimal value);
    }

    @RestController
    public static class InheritedExchange implements ExchangeInterface {
        @Override
        public String read(BigDecimal value) {
            return "";
        }
    }

    // ---- parsing a decimal outside the reader ----

    @RestController
    public static class ParsesWithBigDecimal {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return new BigDecimal(v).toPlainString();
        }
    }

    @RestController
    public static class ParsesWithDoubleValueOf {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return String.valueOf(Double.valueOf(v));
        }
    }

    @RestController
    public static class ParsesWithFloatValueOf {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return String.valueOf(Float.valueOf(v));
        }
    }

    public abstract static class ParsingBase {
        protected String parsed(String v) {
            return new BigDecimal(v).toPlainString();
        }
    }

    /** Its base class parses a decimal; only the parsing rule's walk of the superclasses sees it. */
    @RestController
    public static class ParsesInAnInheritedMethod extends ParsingBase {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return parsed(v);
        }
    }

    @RestController
    public static class ParsesWithNumberFormat {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) throws ParseException {
            return String.valueOf(NumberFormat.getInstance().parse(v));
        }
    }

    // ---- parsing through a reference, a lambda, a default method or an enclosed class (code review, round 1) ----

    /** A constructor reference is no call: ArchUnit records it apart (finding 1). */
    @RestController
    public static class ParsesWithAConstructorReference {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            Function<String, BigDecimal> parse = BigDecimal::new;
            return parse.apply(v).toPlainString();
        }
    }

    /** A method reference is no call either (finding 1). */
    @RestController
    public static class ParsesWithAMethodReference {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            Function<String, Double> parse = Double::valueOf;
            return String.valueOf(parse.apply(v));
        }
    }

    /** A lambda's body is a method of the class that holds it, so its call is the class's own. */
    @RestController
    public static class ParsesInALambda {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            Function<String, String> parse = value -> new BigDecimal(value).toPlainString();
            return parse.apply(v);
        }
    }

    /** A mapped default method of an interface, inherited unchanged (finding 2). */
    public interface ParsingDefault {
        @GetMapping("/x")
        default String read(@RequestParam("v") String v) {
            return new BigDecimal(v).toPlainString();
        }
    }

    @RestController
    public static class ParsesInADefaultMethod implements ParsingDefault {}

    /** An anonymous class is a class of its own, enclosed in the controller. */
    @RestController
    public static class ParsesInAnAnonymousClass {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            Function<String, BigDecimal> parse = new Function<>() {
                @Override
                public BigDecimal apply(String value) {
                    return new BigDecimal(value);
                }
            };
            return parse.apply(v).toPlainString();
        }
    }

    // ---- code review of M2-U7, round 2 ----

    /**
     * Its interface lives in ANOTHER package ({@code labplatformtest.elsewhere}) and has a mapped default method that
     * constructs a {@code BigDecimal}: an import by package would hold the controller without the interface's code
     * (finding 1).
     */
    @RestController
    public static class ParsesInAnInterfaceOfAnotherPackage
            implements gy.gov.moh.nphrl.labplatformtest.elsewhere.DecimalRoutes {}

    /** A subclass of {@code NumberFormat}: the call's target is {@code ChoiceFormat}, matched by type, not by name. */
    @RestController
    public static class ParsesWithChoiceFormat {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) throws ParseException {
            return String.valueOf(new ChoiceFormat("0#a|1#b").parse(v));
        }
    }

    /** {@code parseObject} of a {@code java.text.Format}: the call's target is {@code Format}, no number format. */
    @RestController
    public static class ParsesWithFormatParseObject {
        private Format format;

        @GetMapping("/x")
        public String read(@RequestParam("v") String v) throws ParseException {
            return String.valueOf(format.parseObject(v));
        }
    }

    /** {@code MessageFormat.parse} reads numbers ({@code {0,number}}) as {@code Double} or {@code Long}. */
    @RestController
    public static class ParsesWithMessageFormat {
        private MessageFormat format;

        @GetMapping("/x")
        public String read(@RequestParam("v") String v) throws ParseException {
            return String.valueOf(format.parse(v)[0]);
        }
    }

    /** Spring's {@code NumberUtils.parseNumber} makes a {@code BigDecimal} from a {@code String}. */
    @RestController
    public static class ParsesWithSpringNumberUtils {
        @GetMapping("/x")
        public String read(@RequestParam("v") String v) {
            return NumberUtils.parseNumber(v, BigDecimal.class).toPlainString();
        }
    }

    // ---- a controller without an annotation of its own (Spring searches the type hierarchy) ----

    @RestController
    public static class ControllerBase {
        @GetMapping("/a")
        public String a(@RequestParam("v") String v) {
            return "";
        }
    }

    /**
     * No annotation of its own: Spring finds {@code @RestController} on its superclass and maps it as a handler if it
     * is a bean, so the rules read it too.
     */
    public static class UnannotatedSubclassOfAController extends ControllerBase {
        @GetMapping("/b")
        public String b(BigDecimal value) {
            return "";
        }
    }

    // ---- allowed forms, for the rule's own check that a raw body is accepted ----

    @RestController
    public static class AllowedForms {
        @GetMapping("/x/{id}")
        public String read(
                @PathVariable String id, @RequestParam("q") String q, @RequestHeader("h") String h, InputStream body) {
            return "";
        }
    }
}
