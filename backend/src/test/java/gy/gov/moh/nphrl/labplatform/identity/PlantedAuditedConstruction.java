package gy.gov.moh.nphrl.labplatform.identity;

import java.util.function.Function;

/**
 * Planted for rule 4 of {@code ReadAuditArchitectureTest} (main-application plan, section 5d, step M4.6): a class other
 * than {@link ReadAudit} that calls {@link Audited}'s constructor and references it. The constructor is
 * package-private, so the planted class has to be in {@code identity}'s package; it is test code, never in a context,
 * and is read as a class only (imported on its own by the rule's test). From any other package the compiler refuses the
 * call.
 */
public final class PlantedAuditedConstruction {

    private PlantedAuditedConstruction() {}

    static Object call(Object body) {
        return new Audited<>(body);
    }

    static Function<Object, Object> reference() {
        return Audited::new;
    }
}
