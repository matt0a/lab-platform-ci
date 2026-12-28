package gy.gov.moh.nphrl.labplatform.shared;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The check that a published event's text component is a code, not free text (plan M2.15, Amendment 25; deferred item
 * 52). A published event may be stored in Spring Modulith's {@code event_publication} table and, with another event
 * store, written in its log lines, so it carries only ids, codes, counts, times and flags. A code here is a letter or
 * digit followed by at most 63 letters, digits, {@code _}, {@code .}, {@code :} or {@code -}: no space, so no sentence
 * fits. The refusal names the component and never the value.
 *
 * <p>Used by the records whose text components no rule of their own validates: {@code SampleRegistered.priority},
 * {@code ExportGenerated.format}, {@code preset} and {@code facilityCode}, {@code QcRunRejectRulesAdded.newRuleCodes}
 * and {@code ResultRecorded.flags}. {@code PublishedEventsArchitectureTest} pins every published event's components.
 *
 * <p><b>What this check does not do</b> (privacy review of M2-U7 and M2-U6, note U7-1). It refuses sentences, not
 * identifiers: a value shaped like a patient code or an accession number is a code by this pattern and passes. The
 * protection against an identifier in an event is the reviewed list of components and the source of each value
 * ({@code PublishedEventsArchitectureTest.STRING_COMPONENTS}): every value comes from configuration or a fixed set,
 * never from a request. A refusal of identifier shapes here was considered and not taken: a facility code configured
 * in such a shape would make an export fail.
 */
public final class EventCodes {

    /** A code: no space, at most 64 characters. */
    static final Pattern CODE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}");

    private EventCodes() {}

    /**
     * {@code value} itself if it is a code.
     *
     * @throws NullPointerException if {@code value} is null (with the component's name)
     * @throws IllegalArgumentException if it is not a code (the text names the component, not the value)
     */
    public static String requireCode(String value, String component) {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(value, component);
        if (!CODE.matcher(value).matches()) {
            throw new IllegalArgumentException(
                    component + " must be a code (a letter or digit, then up to 63 letters, digits or _ . : -)");
        }
        return value;
    }

    /** {@code value} itself if it is null or a code; see {@link #requireCode}. */
    public static String requireCodeOrNull(String value, String component) {
        return value == null ? null : requireCode(value, component);
    }

    /** {@code values} itself if every element is a code; see {@link #requireCode}. */
    public static List<String> requireCodes(List<String> values, String component) {
        Objects.requireNonNull(values, component);
        for (String value : values) {
            requireCode(value, component);
        }
        return values;
    }
}
