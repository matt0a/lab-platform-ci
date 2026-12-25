package gy.gov.moh.nphrl.labplatform.config;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * What a row of a file may carry for one form version: its importable projection (main-application plan 5c (b), S5.4).
 * Computed by the config module from the form's schema ({@link ResultForms#importProjection}).
 *
 * <table>
 *   <caption>A top-level property of the form that is ...</caption>
 *   <tr><th>Property</th><th>In the projection</th></tr>
 *   <tr><td>a number</td><td>yes, {@link Kind#NUMBER}</td></tr>
 *   <tr><td>an integer</td><td>yes, {@link Kind#INTEGER}</td></tr>
 *   <tr><td>a string or integer with {@code enum}</td><td>yes, {@link Kind#ENUM}: a cell may hold the code or its
 *       configured label ({@code x-enum-labels})</td></tr>
 *   <tr><td>a string whose {@code pattern} is on the reviewed code-pattern list and whose {@code maxLength} is at most
 *       32</td><td>yes, {@link Kind#CODE}</td></tr>
 *   <tr><td>a string with {@code format} {@code date} or {@code date-time}</td><td>yes, {@link Kind#DATE},
 *       {@link Kind#DATE_TIME}</td></tr>
 *   <tr><td>a boolean</td><td>yes, {@link Kind#BOOLEAN}</td></tr>
 *   <tr><td>any other string (free text such as {@code comment}), an array or an object</td><td>no</td></tr>
 * </table>
 *
 * A form is <b>importable</b> when it has no isolates field and every required property is in the projection.
 * Validation of a row is still against the whole form, so conditional rules ({@code allOf}) apply.
 *
 * @param fields the projected properties, in the form's order
 * @param refusal why the form is not importable; empty when it is
 */
public record ImportProjection(List<Field> fields, Optional<NotImportable> refusal) {

    /**
     * The reviewed code patterns (plan 5c (b)): a string field with one of these patterns, and a {@code maxLength} of
     * at most {@link #MAX_CODE_LENGTH}, is a code. Today one entry: the kit lot. Adding one is a reviewed change.
     */
    public static final List<String> REVIEWED_CODE_PATTERNS = List.of("^[A-Z0-9-]{3,20}$");

    /** The longest {@code maxLength} a code field may have. */
    public static final int MAX_CODE_LENGTH = 32;

    public ImportProjection {
        fields = List.copyOf(fields);
        Objects.requireNonNull(refusal, "refusal");
    }

    /** True when the form is importable. */
    public boolean importable() {
        return refusal.isEmpty();
    }

    /** The projected field {@code name}, if any. */
    public Optional<Field> field(String name) {
        return fields.stream().filter(field -> field.name().equals(name)).findFirst();
    }

    /** What a projected field holds. */
    public enum Kind {
        NUMBER,
        INTEGER,
        ENUM,
        CODE,
        DATE,
        DATE_TIME,
        BOOLEAN
    }

    /** Why a form is not importable. */
    public enum NotImportable {
        /** The form has an isolates field (the culture form): its results come another way (plan 5c, out of scope). */
        HAS_ISOLATES,
        /** A required property is not in the projection (for example required free text). */
        REQUIRED_FIELD_NOT_IMPORTABLE
    }

    /**
     * One projected property.
     *
     * @param name the property's name in the form, e.g. {@code value} or {@code kit_lot}
     * @param required true if the form's {@code required} lists it
     * @param enumCodes for {@link Kind#ENUM}: the codes in the form's order, as text ({@code 8} for an integer code);
     *     else empty
     * @param enumLabels for {@link Kind#ENUM}: code to its configured label; else empty
     * @param pattern for {@link Kind#CODE}: its reviewed pattern; else null
     * @param integer true for a field of JSON type {@code integer}, an enum of integer codes (the RPR titre)
     *     included: a row's value for it is written as an integral JSON number (main-application plan S5.7)
     */
    public record Field(
            String name,
            Kind kind,
            boolean required,
            List<String> enumCodes,
            Map<String, String> enumLabels,
            String pattern,
            boolean integer) {

        public Field {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(kind, "kind");
            enumCodes = List.copyOf(enumCodes);
            enumLabels = Map.copyOf(enumLabels);
        }
    }
}
