package gy.gov.moh.nphrl.labplatform.shared.internal;

import gy.gov.moh.nphrl.labplatform.shared.FailureAnalyzerOrder;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.source.ConfigurationProperty;
import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.origin.Origin;
import org.springframework.core.annotation.Order;

/**
 * A setting whose value is refused while the settings are bound is reported without its value (plan M2.6w, Amendment
 * 26; {@code docs/DEFERRED.md} item 55). Spring Boot's own {@code BindFailureAnalyzer} prints the value
 * ({@code Value: "…"}) and a reason built from the root cause's message, which can hold the value too; a secret typed
 * into a wrong typed setting would then be printed when the start fails on it. This analyzer answers a
 * {@link BindException} anywhere in the failure's chain, ahead of Spring Boot's ({@link FailureAnalyzerOrder}):
 *
 * <ul>
 *   <li><b>With a property</b> (the value was refused while the binder converted or bound it): the setting's name, its
 *       origin when there is one, as Spring Boot prints origins (a file and its line, or a property source's name),
 *       and the target's type.
 *   <li><b>Without a property, for a target of the application</b> (a class whose package starts with
 *       {@value #APPLICATION_PACKAGE}) whose refusal is one of its own texts: it declines. These are the application's
 *       settings records refusing in their constructors with a constant; Spring Boot's report of them prints that
 *       constant as its reason and no {@code Value:} line. "One of its own texts" means: the root cause's message
 *       equals a {@code static final String} declared in the target's top-level class or a class nested in it (so a
 *       nested record refusing with its enclosing record's constant counts). Any other refusal of such a record (a
 *       library's parse of a text, a message built from the value) gets the sentence of the next item instead, so
 *       the convention "refuse with a constant" no longer needs to hold for nothing to leak (privacy review of units
 *       M2-U5 and M2-U6b, note U6b-1).
 *   <li><b>Without a property, for any other target, or a refusal that is not the record's own text:</b> the name
 *       the setting was bound under and the target's type.
 * </ul>
 *
 * <p>Never printed: the value, any exception's message, the reason. Names, origins and types are metadata (Amendment
 * 22, change (d)). Not covered: a custom {@code Origin} whose text could hold a value (Spring Boot's own origins print
 * names, resources and lines), and the values other reports print ({@code ENVIRONMENT.md}).
 *
 * <p>Registered in {@code META-INF/spring.factories}; no-argument constructor, since at a failed configuration load
 * there is no application context to give one.
 */
@Order(FailureAnalyzerOrder.REFUSED_SETTING)
class RefusedSettingFailureAnalyzer extends AbstractFailureAnalyzer<BindException> {

    /** The application's own package, the dot included, so that a library named like it is not taken for it. */
    static final String APPLICATION_PACKAGE = "gy.gov.moh.nphrl.labplatform.";

    /** How every description of a refused setting ends. */
    static final String VALUE_NOT_SHOWN = ": its value was refused; the value is not shown here.";

    /** What the operator should do. */
    static final String ACTION =
            "Check this setting in the configuration it names; ENVIRONMENT.md lists the application's settings.";

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, BindException cause) {
        String target = String.valueOf(cause.getTarget().getType());
        ConfigurationProperty property = cause.getProperty();
        if (property != null) {
            StringBuilder description = new StringBuilder("The setting '")
                    .append(property.getName())
                    .append("'");
            Origin origin = property.getOrigin();
            if (origin != null) {
                description.append(" (set in ").append(origin).append(")");
            }
            description.append(" could not be bound to ").append(target).append(VALUE_NOT_SHOWN);
            return new FailureAnalysis(description.toString(), ACTION, cause);
        }
        Class<?> type = cause.getTarget().getType().resolve();
        if (type != null && type.getName().startsWith(APPLICATION_PACKAGE) && refusesWithItsOwnText(type, cause)) {
            return null; // a settings record of the application refused in its constructor with one of its constants
        }
        return new FailureAnalysis(
                "A setting under '" + cause.getName() + "' could not be bound to " + target + VALUE_NOT_SHOWN,
                ACTION,
                cause);
    }

    /**
     * Whether the deepest cause's message is a {@code static final String} declared in {@code type}'s top-level class
     * or in a class nested in it, at any depth. A field that cannot be read does not count.
     */
    static boolean refusesWithItsOwnText(Class<?> type, Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable root = failure;
        while (root.getCause() != null && seen.add(root)) {
            root = root.getCause();
        }
        String message = root.getMessage();
        Class<?> top = type;
        while (top.getEnclosingClass() != null) {
            top = top.getEnclosingClass();
        }
        return message != null && declares(top, message);
    }

    private static boolean declares(Class<?> type, String message) {
        for (Field field : type.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers) && field.getType() == String.class) {
                try {
                    field.setAccessible(true);
                    if (message.equals(field.get(null))) {
                        return true;
                    }
                } catch (ReflectiveOperationException | RuntimeException unreadable) {
                    // Not readable: not one of the record's texts.
                }
            }
        }
        for (Class<?> nested : type.getDeclaredClasses()) {
            if (declares(nested, message)) {
                return true;
            }
        }
        return false;
    }
}
