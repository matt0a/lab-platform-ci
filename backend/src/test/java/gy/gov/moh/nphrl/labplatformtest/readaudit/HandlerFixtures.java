package gy.gov.moh.nphrl.labplatformtest.readaudit;

import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudit;
import gy.gov.moh.nphrl.labplatform.identity.ReadAuditExempt;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatformtest.readaudit.IdentifierFixtures.PlantedRow;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures.Identified;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures.Plain;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.service.annotation.GetExchange;

/**
 * Planted handlers for rule 2's handler set and its reviewed lists (the unit's privacy review, round 1, findings 1 to 3;
 * code review, round 1, findings 1 and 8). Each must be refused for the reason its name gives, except the accepted
 * control. Never instantiated and never in a context; a {@code @TestConfiguration} holder for the same reason as
 * {@link ReadAuditFixtures}.
 */
@TestConfiguration(proxyBeanMethods = false)
public class HandlerFixtures {

    private HandlerFixtures() {}

    private static Plain plain() {
        return new Plain(UUID.randomUUID(), "serology", 1);
    }

    /** An {@code @ExceptionHandler} declared in the controller itself, answering an identified record unwrapped. */
    @RestController
    public static class LocalExceptionHandlerUnwrapped {
        @GetMapping("/a")
        public Plain read() {
            return plain();
        }

        @ExceptionHandler(IllegalStateException.class)
        public ResponseEntity<Identified> existing(IllegalStateException refused) {
            return ResponseEntity.ok(new Identified(UUID.randomUUID(), "x", "serology"));
        }
    }

    /** Accepted: a controller-local {@code @ExceptionHandler} answering an {@code Audited} from {@code detail}. */
    @RestController
    public static class LocalExceptionHandlerAudited {
        private final ReadAudit audit;

        public LocalExceptionHandlerAudited(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public Plain read() {
            return plain();
        }

        @ExceptionHandler(IllegalStateException.class)
        public Audited<Identified> existing(IllegalStateException refused) {
            return audit.detail(ReadKind.SAMPLE_VIEWED, new Identified(UUID.randomUUID(), "x", "serology"));
        }
    }

    /** A static mapped handler and a static {@code @ExceptionHandler}, each answering an identified record. */
    @RestController
    public static class StaticHandlers {
        @GetMapping("/a")
        public static Identified read() {
            return new Identified(UUID.randomUUID(), "x", "serology");
        }

        @ExceptionHandler(IllegalStateException.class)
        public static Identified existing(IllegalStateException refused) {
            return new Identified(UUID.randomUUID(), "x", "serology");
        }
    }

    /** An unannotated base class whose {@code @ExceptionHandler} answers an identified record. */
    public static class ExceptionHandlerBase {
        @ExceptionHandler(IllegalStateException.class)
        public Identified inheritedExisting(IllegalStateException refused) {
            return new Identified(UUID.randomUUID(), "x", "serology");
        }
    }

    /** A controller that inherits that {@code @ExceptionHandler}. */
    @RestController
    public static class InheritsAnExceptionHandler extends ExceptionHandlerBase {
        @GetMapping("/a")
        public Plain read() {
            return plain();
        }
    }

    /** A handler mapped by {@code @HttpExchange} (banned by {@code WebArchitectureTest}, read here all the same). */
    @RestController
    public static class ExchangeMapped {
        @GetExchange("/a")
        public Identified read() {
            return new Identified(UUID.randomUUID(), "x", "serology");
        }
    }

    /** Two exempt creates with the same name: only the first is reviewed (by its parameter types) in the test. */
    @RestController
    public static class OverloadedExempt {
        @PostMapping("/a")
        @ReadAuditExempt("planted")
        public ResponseEntity<Identified> create(String key) {
            return ResponseEntity.ok(new Identified(UUID.randomUUID(), key, "serology"));
        }

        @PostMapping("/b")
        @ReadAuditExempt("planted")
        public ResponseEntity<Identified> create(String key, String other) {
            return ResponseEntity.ok(new Identified(UUID.randomUUID(), key + other, "serology"));
        }
    }

    /** A body of bare text, whose content no rule reads. */
    @RestController
    public static class TextAnswer {
        @GetMapping("/a")
        public String read() {
            return "x";
        }
    }

    /** A text body inside a top-level {@code ResponseEntity}. */
    @RestController
    public static class TextEntityAnswer {
        @GetMapping("/a")
        public ResponseEntity<CharSequence> read() {
            return ResponseEntity.ok("x");
        }
    }

    /** An answer holding a field of the allow-list's kind: named like an identifier, without the annotation. */
    @RestController
    public static class AnswersAnUnannotatedIdentifierField {
        @GetMapping("/a")
        public PlantedRow read() {
            return new PlantedRow("x");
        }
    }

    /**
     * A working record that holds accessioning's {@code SampleRef}, as {@code RowValidator$ValidatedRow} does (unit
     * S5-U3's privacy review, note 3).
     */
    public record HoldsASampleRef(SampleLookup.SampleRef sample, int rowNo) {}

    /** A record that holds that record: the walk must reach the accession number two records down. */
    public record HoldsAHolderOfASampleRef(HoldsASampleRef row) {}

    /** An answer that reaches {@code SampleRef} through two nested records. */
    @RestController
    public static class AnswersASampleRefTwoRecordsDown {
        @GetMapping("/a")
        public HoldsAHolderOfASampleRef read() {
            return null;
        }
    }

    // ==== Round 2 of the unit's reviews ====

    /** A root array of text (privacy review, round 2, note 3). */
    @RestController
    public static class TextArrayAnswer {
        @GetMapping("/a")
        public String[] read() {
            return new String[] {"x"};
        }
    }

    /** A root list of text. */
    @RestController
    public static class TextListAnswer {
        @GetMapping("/a")
        public List<String> read() {
            return List.of("x");
        }
    }

    /** A root set of text. */
    @RestController
    public static class TextSetAnswer {
        @GetMapping("/a")
        public Set<String> read() {
            return Set.of("x");
        }
    }

    /** An async answer holding an audited record (privacy review, round 2, note 7): refused, not walked. */
    @RestController
    public static class FutureOfAnAudited {
        private final ReadAudit audit;

        public FutureOfAnAudited(ReadAudit audit) {
            this.audit = audit;
        }

        @GetMapping("/a")
        public CompletableFuture<Audited<Identified>> read() {
            return CompletableFuture.completedFuture(
                    audit.detail(ReadKind.SAMPLE_VIEWED, new Identified(UUID.randomUUID(), "x", "serology")));
        }
    }

    /** A deferred answer of an identified record: refused, not walked. */
    @RestController
    public static class DeferredIdentified {
        @GetMapping("/a")
        public DeferredResult<Identified> read() {
            return new DeferredResult<>();
        }
    }

    /** Answers a record whose component is written as {@code accessionNo} by its accessor (code review, round 2). */
    @RestController
    public static class AnswersWrittenByItsAccessor {
        @GetMapping("/a")
        public IdentifierFixtures.WrittenByItsAccessor read() {
            return new IdentifierFixtures.WrittenByItsAccessor("x");
        }
    }

    /** Answers a record whose component is written as {@code patient_code} by its field. */
    @RestController
    public static class AnswersWrittenAsPatientCode {
        @GetMapping("/a")
        public IdentifierFixtures.WrittenAsPatientCode read() {
            return new IdentifierFixtures.WrittenAsPatientCode("x");
        }
    }

    /** Answers a record whose component is renamed on its canonical constructor's parameter. */
    @RestController
    public static class AnswersWrittenByItsConstructor {
        @GetMapping("/a")
        public IdentifierFixtures.WrittenByItsConstructor read() {
            return new IdentifierFixtures.WrittenByItsConstructor("x");
        }
    }

    /** A generic base whose mapped method takes a type variable. */
    public static class GenericBase<T> {
        @PostMapping("/a")
        public Plain save(T body) {
            return plain();
        }
    }

    /**
     * A generic override: {@code save(String)} over {@code GenericBase<T>.save(T)}. Spring selects the override;
     * {@code handlers()} walks the base's declaration (the control of {@code springSelectsNoHandlerRule2Misses}).
     */
    @RestController
    public static class GenericOverride extends GenericBase<String> {
        @Override
        public Plain save(String body) {
            return plain();
        }
    }

    /** Two exempt overloads whose parameters differ only by package (privacy review, round 2, note 9). */
    @RestController
    public static class OverloadedByPackage {
        @PostMapping("/a")
        @ReadAuditExempt("planted")
        public ResponseEntity<Identified> create(java.util.Date when) {
            return ResponseEntity.ok(new Identified(UUID.randomUUID(), "x", "serology"));
        }

        @PostMapping("/b")
        @ReadAuditExempt("planted")
        public ResponseEntity<Identified> create(java.sql.Date when) {
            return ResponseEntity.ok(new Identified(UUID.randomUUID(), "x", "serology"));
        }
    }

    /** A view, which renders the model into the body (privacy review, round 2, note 8). */
    public static class PlantedView implements org.springframework.web.servlet.View {
        @Override
        public void render(
                java.util.Map<String, ?> model,
                jakarta.servlet.http.HttpServletRequest request,
                jakarta.servlet.http.HttpServletResponse response) {}
    }

    /** A view resolver. */
    public static class PlantedViewResolver implements org.springframework.web.servlet.ViewResolver {
        @Override
        public org.springframework.web.servlet.View resolveViewName(String viewName, java.util.Locale locale) {
            return null;
        }
    }

    /** Boot's error view resolver. */
    public static class PlantedErrorViewResolver
            implements org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver {
        @Override
        public org.springframework.web.servlet.ModelAndView resolveErrorView(
                jakarta.servlet.http.HttpServletRequest request,
                org.springframework.http.HttpStatus status,
                java.util.Map<String, Object> model) {
            return null;
        }
    }

    /** Answers a record renamed on a non-canonical constructor's parameter (round 2 batch confirm, suggestion 1). */
    @RestController
    public static class AnswersRenamedByAnotherConstructor {
        @GetMapping("/a")
        public IdentifierFixtures.RenamedByAnotherConstructor read() {
            return new IdentifierFixtures.RenamedByAnotherConstructor("x");
        }
    }
}
