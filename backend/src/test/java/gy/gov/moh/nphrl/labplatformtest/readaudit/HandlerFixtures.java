package gy.gov.moh.nphrl.labplatformtest.readaudit;

import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudit;
import gy.gov.moh.nphrl.labplatform.identity.ReadAuditExempt;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatformtest.readaudit.IdentifierFixtures.PlantedRow;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures.Identified;
import gy.gov.moh.nphrl.labplatformtest.readaudit.ReadAuditFixtures.Plain;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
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
}
