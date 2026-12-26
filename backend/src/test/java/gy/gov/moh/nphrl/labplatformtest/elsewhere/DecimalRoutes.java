package gy.gov.moh.nphrl.labplatformtest.elsewhere;

import java.math.BigDecimal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * For {@code WebArchitectureTest} (code review of M2-U7, round 2, finding 1): an interface in another package than its
 * controller ({@code WebFixtures.ParsesInAnInterfaceOfAnotherPackage}), whose mapped default method constructs a
 * {@code BigDecimal} from a request parameter. Its parameter is an allowed form; only its code breaks the rule. Never
 * implemented by a bean; read as a class by ArchUnit.
 */
public interface DecimalRoutes {

    @GetMapping("/x")
    default String read(@RequestParam("v") String v) {
        return new BigDecimal(v).toPlainString();
    }
}
