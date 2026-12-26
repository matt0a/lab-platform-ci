package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.Audited;
import org.springdoc.core.converters.ConverterUtils;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.stereotype.Component;

/**
 * Registers {@link Audited} with springdoc as a response wrapper, once, when the context starts (main-application plan,
 * section 5d, part (c); step M4.5a): springdoc then describes a handler declared {@code Audited<T>} (or
 * {@code ResponseEntity<Audited<T>>}) by its first type argument {@code T}, as it does {@code ResponseEntity}
 * ({@code SpringDocUtils.addResponseWrapperToIgnore}, read in springdoc 3.2.0: {@code ConverterUtils}'s list of result
 * wrappers, resolved through {@code containedType(0)} by {@code ResponseSupportConverter}). So the API description,
 * and the client generated from it, are the same as for the bare body.
 *
 * <p>The list is springdoc's, static and shared by every context of the JVM; a second context does not add a second
 * entry. The class literal {@code Audited.class} here is the one the read-audit rules allow outside {@code ReadAudit}
 * and the controllers (rule 4, M4.6).
 */
@Component
class AuditedOpenApi {

    AuditedOpenApi() {
        if (!ConverterUtils.isResponseTypeWrapper(Audited.class)) {
            SpringDocUtils.getConfig().addResponseWrapperToIgnore(Audited.class);
        }
    }
}
