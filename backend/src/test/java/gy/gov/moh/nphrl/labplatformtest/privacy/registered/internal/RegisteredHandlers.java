package gy.gov.moh.nphrl.labplatformtest.privacy.registered.internal;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import gy.gov.moh.nphrl.labplatformtest.privacy.elsewhere.AbstractFigureRoutes;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Planted controllers of {@code PrivacyArchitectureTest} (code review round 3 of unit M4-C2, findings 2, 5 and 6): handler
 * methods Spring registers that the guard once missed or never planted. Each planted controller answers a raw count; each
 * control answers a shown one the same way.
 *
 * <ul>
 *   <li>a STATIC {@code @GetMapping} and a STATIC {@code @ExceptionHandler} (finding 2: Spring's
 *       {@code MethodIntrospector} filters only bridge, synthetic and {@code Object} methods, never static ones);
 *   <li>{@code @HttpExchange} directly and through {@code @GetExchange} (suggestion 5: {@code RequestMappingHandlerMapping}
 *       registers them on a controller);
 *   <li>a mapping on an abstract interface method, implemented with no annotation (suggestion 6, U1);
 *   <li>a home-made annotation carrying {@code @RequestMapping} (suggestion 6, U3).
 * </ul>
 *
 * <p>The holder is a {@code @TestConfiguration}, so Spring Boot's {@code TestTypeExcludeFilter} leaves it and every
 * controller nested in it out of any test's component scan, as {@code TestSourceStereotypesTest} requires (the form of
 * {@code labplatformtest.web.WebFixtures}). Outside the main package, never instantiated.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RegisteredHandlers {

    private RegisteredHandlers() {}

    record StaticRaw(long count) {}

    record StaticPending(long open) {}

    record ShownStatic(ShownCount count) {}

    record ShownStaticPending(ShownCount open) {}

    record Exchanged(long count) {}

    record ExchangedDirect(long count) {}

    record ShownExchanged(ShownCount count) {}

    record RawAbstract(long count) {}

    record ShownAbstract(ShownCount count) {}

    record RawMeta(long count) {}

    record ShownMeta(ShownCount count) {}

    /** Static handler methods answering raw counts. */
    @RestController
    public static class StaticHandlers {

        @GetMapping("/planted/static")
        static StaticRaw count() {
            return new StaticRaw(3);
        }

        @ExceptionHandler(IllegalStateException.class)
        static ResponseEntity<StaticPending> tooMany(IllegalStateException problem) {
            return ResponseEntity.status(409).body(new StaticPending(3));
        }
    }

    /** The controls: the same static handlers, answering shown counts. */
    @RestController
    public static class ShownStaticHandlers {

        @GetMapping("/planted/static-shown")
        static ShownStatic count() {
            return null;
        }

        @ExceptionHandler(IllegalStateException.class)
        static ResponseEntity<ShownStaticPending> tooMany(IllegalStateException problem) {
            return null;
        }
    }

    /** Exchange-annotated handler methods, and the control. */
    @RestController
    public static class ExchangeHandlers {

        @GetExchange("/planted/exchange")
        Exchanged exchanged() {
            return new Exchanged(3);
        }

        @HttpExchange(url = "/planted/exchange-direct", method = "GET")
        ExchangedDirect direct() {
            return new ExchangedDirect(3);
        }

        @GetExchange("/planted/exchange-shown")
        ShownExchanged shown() {
            return null;
        }
    }

    /** Implements an abstract mapped interface method with no annotation of its own. */
    @RestController
    public static class AbstractMapped implements AbstractFigureRoutes<RawAbstract> {

        @Override
        public RawAbstract abstractFigure() {
            return new RawAbstract(3);
        }
    }

    /** The control. */
    @RestController
    public static class ShownAbstractMapped implements AbstractFigureRoutes<ShownAbstract> {

        @Override
        public ShownAbstract abstractFigure() {
            return null;
        }
    }

    /** A home-made mapping annotation, and the control. */
    @RestController
    public static class MetaMapped {

        @FigureGet
        ResponseEntity<RawMeta> meta() {
            return ResponseEntity.ok(new RawMeta(3));
        }

        @FigureGet
        ShownMeta shownMeta() {
            return null;
        }
    }
}
