package gy.gov.moh.nphrl.labplatform.shared.logging;

import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Turns one log argument into text without SLF4J's formatter (plan M2.6a, Amendment 13, measure 1).
 *
 * <p>SLF4J formats a {@code Throwable} argument with its {@code toString()}, which holds its message; it formats
 * collections and maps through their own {@code toString()}, which formats their elements the same way; and when an
 * argument's {@code toString()} throws, it prints that exception with its stack trace straight to standard error. This
 * class does none of that:
 *
 * <ul>
 *   <li>a {@code Throwable}, wherever it stands, is its class name only;
 *   <li>arrays (of objects and of primitives) are walked by this class, never through their own {@code toString()},
 *       except that an array of {@code char} or of {@code byte} is only its length, {@code char[n]} or
 *       {@code byte[n]} (correction 2: a {@code char[]} is the usual carrier of a password, and neither may spell out
 *       a value one character at a time);
 *   <li>a collection or a map is walked by this class only when its runtime class is EXACTLY one of
 *       {@link #WALKED_CONTAINERS} (correction 2), whose iteration runs JDK code only; a map's keys and values are
 *       both walked. A container of any other class (a hand-written one, a Hibernate collection that would load
 *       itself, a JDK wrapper or view that hands iteration on such as {@code Collections.unmodifiableList},
 *       {@code synchronizedList}, {@code checkedList}, a {@code subList} or a {@code TreeSet} range view) is printed
 *       like any unlisted object, below, and none of its methods is called;
 *   <li>a {@code Character} that is an element of an array or a container is {@value #WITHHELD} (correction 2); as
 *       the argument itself it is printed;
 *   <li>the walk is bounded: at most {@value #MAX_DEPTH} levels of containers and {@value #MAX_ELEMENTS} elements a
 *       container; beyond a bound, and at a cycle (a container met again inside itself, by identity), the rest is
 *       {@value #WITHHELD}, always whole elements between separators;
 *   <li><b>no text is ever cut</b> (code review of M2-U2a, round 1, finding 1): an argument whose text would be longer
 *       than {@value #MAX_CHARS} characters is withheld WHOLE, {@value #TOO_LONG} standing for all of it; the walk
 *       stops as soon as the budget is passed, so work and memory stay bounded. A cut would split a value that the
 *       message pattern or the next argument completes (pattern {@code "{}2"}, an argument ending in
 *       {@code NPHRL-261208-001}), and the encoder, which scrubs the whole line, would then see a prefix that has lost
 *       its shape. Nothing here scrubs: the one scrub is the encoder's, over the assembled line, so a value that runs
 *       across an argument and the pattern, or across two arguments, is replaced as one (a scrub of each argument
 *       alone could replace a value's first part and leave the rest, e.g. {@code [patient code]L-261208-0012}). An
 *       argument's NEIGHBOUR is data too (code review of M2-U2a, round 2, finding 1): when one argument is withheld,
 *       {@link RedactedEvent} withholds the event's other arguments as well ({@link #WITH_A_WITHHELD_ONE}), so that no
 *       part of a value is left beside a token ({@link #render} says which arguments were withheld);
 *   <li>default deny for everything else (Amendment 13, correction 1): only a value whose runtime class is EXACTLY
 *       one of {@link #LISTED} (identity of {@code getClass()}, never {@code instanceof}, so a subclass or another
 *       implementation of a listed type is not listed) is printed through its own {@code toString()}, inside a
 *       {@code try}: if it throws anything, the text is {@value #TO_STRING_FAILED}, and what it threw is neither
 *       logged nor printed;
 *   <li>four kinds are rendered by a JDK accessor that cannot be overridden, never by {@code toString()}: any enum
 *       (a constant with its own class body included) by the final {@code Enum.name()}, a {@code Class} by
 *       {@code getName()} ({@code Class} is final), a {@code Charset} by the final {@code name()}, and (Amendment 13,
 *       correction 4) a {@code java.lang.reflect.Method} ({@code Method} is final) as its declaring class's name, a dot
 *       and its name ({@code getDeclaringClass().getName()} and {@code getName()}): Spring Modulith passes a failed
 *       listener's {@code Method} as an argument, and a method's class and name are code, not data;
 *   <li>any other object is its simple class name, {@code @} and its identity hash in hexadecimal
 *       ({@code PgConnection@1f2a3b}), and none of its methods is called (not {@code toString()}, not
 *       {@code hashCode()}). Not listed on purpose: {@code URI} (its text can carry user-info and a query; privacy
 *       review of M2-U2a, note 6), {@code URL} (its text comes from a replaceable stream handler),
 *       {@code CharBuffer} and every other {@code CharSequence} (a buffer can wrap a foreign sequence),
 *       {@code Path} (an interface), {@code TimeZone} and {@code ZoneId} other than {@code ZoneOffset}. Adding a class
 *       to the set is a reviewed change;
 *   <li>if walking a container fails (since correction 2 only a listed container is walked, so in practice one that
 *       another thread changes while it is read), the whole argument is {@value #RENDERING_FAILED}.
 * </ul>
 *
 * <p>Plain class with no Spring dependency: logback creates the appender that uses it before any application context
 * exists. Never throws.
 */
public final class SafeText {

    /**
     * What stands in place of the rest of a container beyond a bound, of a container met again, and of a
     * {@code Character} element: always whole elements, between separators.
     */
    public static final String WITHHELD = "[withheld]";

    /** What stands in place of a value whose {@code toString()} threw. */
    public static final String TO_STRING_FAILED = "[argument withheld: toString() failed]";

    /**
     * What stands in place of a whole argument whose text would be longer than {@value #MAX_CHARS} characters: nothing
     * of it is printed (no cut that could split a value; finding 1 of the code review of M2-U2a). The token says only
     * that the argument was long; its length is not printed.
     */
    public static final String TOO_LONG = "[argument withheld: too long]";

    /** What stands in place of a whole argument whose containers could not be walked. */
    public static final String RENDERING_FAILED = "[argument withheld: rendering failed]";

    /**
     * What stands in place of every other argument (and key-value value) of an event one of whose arguments was
     * withheld (code review of M2-U2a, round 2, finding 1): an argument's neighbour is data too, and printing it alone
     * could leave the part of a value that the withheld argument would have completed. See {@link RedactedEvent}.
     */
    public static final String WITH_A_WITHHELD_ONE = "[argument withheld: another argument of this event was withheld]";

    /**
     * What stands in place of a whole argument that still holds a terminal control character once its complete
     * control sequences are removed (an ESC that begins no complete sequence, or a C1 control character): see
     * {@link #render}.
     */
    public static final String CONTROL_CHARACTERS = "[argument withheld: terminal control characters]";

    /** A complete control sequence: ESC [ or the one-byte CSI (U+009B), parameters, intermediates, a final byte. */
    private static final java.util.regex.Pattern CONTROL_SEQUENCE =
            java.util.regex.Pattern.compile("(?:\\x1B\\[|\\x{9B})[\\x30-\\x3F]*+[\\x20-\\x2F]*+[\\x40-\\x7E]");

    /**
     * The exact runtime classes printed through their own {@code toString()} (plan M2.6a, correction 1). Matched by
     * identity of {@code getClass()}; a test fixes the content.
     */
    public static final Set<Class<?>> LISTED = Set.of(
            String.class,
            StringBuilder.class,
            StringBuffer.class,
            Byte.class,
            Short.class,
            Integer.class,
            Long.class,
            Float.class,
            Double.class,
            BigInteger.class,
            BigDecimal.class,
            AtomicInteger.class,
            AtomicLong.class,
            Boolean.class,
            Character.class,
            UUID.class,
            LocalDate.class,
            LocalTime.class,
            LocalDateTime.class,
            Instant.class,
            OffsetDateTime.class,
            OffsetTime.class,
            ZonedDateTime.class,
            Duration.class,
            Period.class,
            Year.class,
            YearMonth.class,
            MonthDay.class,
            ZoneOffset.class,
            Inet4Address.class,
            Inet6Address.class,
            InetSocketAddress.class,
            File.class,
            Locale.class,
            StackTraceElement.class);

    /**
     * The exact runtime classes of the collections and maps that are walked (plan M2.6a, correction 2). Matched by
     * identity of {@code getClass()}; a test fixes the content. A class is here only if every way the JDK offers to
     * obtain an instance of that exact class iterates with JDK code alone: without calling an element's
     * {@code hashCode()}, {@code equals()} or {@code compareTo()}, a comparator, or a collection it wraps. Read in the
     * JDK 21 sources: the array lists, the linked list and the deque walk their arrays or nodes; the hash sets and maps
     * (including {@code ConcurrentHashMap}) walk their tables; the tree map walks its nodes in order without the
     * comparator, and its views ({@code subMap}, {@code headMap}, {@code tailMap}, {@code descendingMap},
     * {@code keySet}) are of other classes; an {@code EnumMap} walks its value array against the enum's constants; the
     * JDK's immutable, empty, singleton and fixed-size classes walk the fields or arrays they hold. The views that the
     * listed classes return ({@code subList}, {@code reversed()}, {@code keySet()}, the copy-on-write list's views)
     * are all of other classes. {@code TreeSet} is NOT here: {@code subSet}, {@code headSet} and {@code tailSet}
     * return an object of exactly that class over a range view, whose iteration calls the comparator or the elements'
     * {@code compareTo()}. The immutable classes are internal, so they are taken from independently constructed
     * samples, deduplicated: {@code List.of()} with no, one and three elements, {@code Set.of()} and {@code Map.of()}
     * the same, {@code Arrays.asList}, {@code Collections.emptyList()}, {@code emptySet()}, {@code emptyMap()},
     * {@code singletonList}, {@code singleton} and {@code singletonMap}.
     */
    public static final Set<Class<?>> WALKED_CONTAINERS = Set.copyOf(List.of(
            ArrayList.class,
            LinkedList.class,
            ArrayDeque.class,
            HashSet.class,
            LinkedHashSet.class,
            HashMap.class,
            LinkedHashMap.class,
            TreeMap.class,
            EnumMap.class,
            ConcurrentHashMap.class,
            CopyOnWriteArrayList.class,
            List.of().getClass(),
            List.of(1).getClass(),
            List.of(1, 2, 3).getClass(),
            Set.of().getClass(),
            Set.of(1).getClass(),
            Set.of(1, 2, 3).getClass(),
            Map.of().getClass(),
            Map.of(1, 1).getClass(),
            Map.of(1, 1, 2, 2, 3, 3).getClass(),
            Arrays.asList(1).getClass(),
            Collections.emptyList().getClass(),
            Collections.emptySet().getClass(),
            Collections.emptyMap().getClass(),
            Collections.singletonList(1).getClass(),
            Collections.singleton(1).getClass(),
            Collections.singletonMap(1, 1).getClass()));

    /** Levels of containers walked; a container nested deeper is {@value #WITHHELD}. */
    public static final int MAX_DEPTH = 4;

    /** Elements (or map entries) shown of one container; the rest is {@value #WITHHELD}. */
    public static final int MAX_ELEMENTS = 50;

    /** The most characters an argument's text may have; a longer one is {@value #TOO_LONG}, whole. */
    public static final int MAX_CHARS = 2_000;

    private SafeText() {}

    /** The safe text of one argument; {@code "null"} for null, as SLF4J writes it. Never throws. */
    public static String of(Object argument) {
        return render(argument).text();
    }

    /**
     * One argument's safe text, and what it stands for (code review of M2-U2a, round 2, finding 1).
     *
     * @param text the text printed for the argument
     * @param withheld the text is a token in place of the WHOLE argument: {@value SafeText#TOO_LONG}, {@value SafeText#RENDERING_FAILED},
     *     or {@value SafeText#TO_STRING_FAILED} for the argument itself; its data is not printed, though it may have been
     *     data
     * @param hidden the argument itself is printed without its data because of its type: its identity (an unlisted
     *     object or container), a throwable's class name, or the length of a {@code char[]} or {@code byte[]}
     */
    record Rendered(String text, boolean withheld, boolean hidden) {}

    /**
     * {@link #of}, with what the text stands for. Never throws.
     *
     * <p><b>Terminal control characters in data (code review of M2-U2a, round 2, point C).</b> Every complete control
     * sequence (a colour, ESC {@code [} or the one-byte CSI U+009B, parameters, a final byte) is REMOVED from the
     * argument's text, with nothing in its place, so a value with a colour inside is whole again when the encoder sees
     * the line and is replaced like any other; and if an ESC or a C1 control character (U+0080 to U+009F) still
     * remains (a sequence begun here and finished elsewhere, another kind of escape), the whole argument is withheld
     * as {@value #CONTROL_CHARACTERS}, and with it the event's other arguments (the group rule). So argument data never
     * holds a terminal control character, and no colour sequence can begin in one argument and end beyond fixed text in
     * another. The scrubber stays transparent to colour sequences, for the ones the console pattern itself writes.
     *
     * <p>Format characters (Unicode Cf, such as U+200B or the soft hyphen), which the scrubber takes between any two
     * characters of a value (plan M2.6t), need no withholding here: whole, one cannot span two arguments, and a
     * supplementary one split into its two halves across two strings is the group rule's case
     * ({@link RedactedEvent#JOINABLE}: a lone surrogate counts as joinable; plan M2.6s).
     */
    static Rendered render(Object argument) {
        try {
            Walk walk = new Walk();
            walk.value(argument, 0);
            if (walk.tooLong) {
                return new Rendered(TOO_LONG, true, false);
            }
            String text = walk.out.toString();
            if (holdsControl(text)) {
                text = CONTROL_SEQUENCE.matcher(text).replaceAll("");
                if (holdsControl(text)) {
                    return new Rendered(CONTROL_CHARACTERS, true, false);
                }
            }
            return new Rendered(text, walk.failedWhole, walk.hiddenWhole);
        } catch (Throwable failure) {
            // Deliberately silent: what was thrown may carry the argument's data.
            return new Rendered(RENDERING_FAILED, true, false);
        }
    }

    /** Whether {@code text} holds an ESC or a C1 control character (U+0080 to U+009F). */
    private static boolean holdsControl(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u001B' || (c >= '\u0080' && c <= '\u009F')) {
                return true;
            }
        }
        return false;
    }

    /** One argument's walk: the text so far, the containers on the current path, and whether the budget is passed. */
    private static final class Walk {

        private final StringBuilder out = new StringBuilder();
        private final Set<Object> path = Collections.newSetFromMap(new IdentityHashMap<>());
        private boolean tooLong;
        /** The argument itself (depth 0) is {@value SafeText#TO_STRING_FAILED}. */
        private boolean failedWhole;
        /** The argument itself (depth 0) is printed by its type only, without its data. */
        private boolean hiddenWhole;

        /** {@code depth} is the number of containers {@code value} stands inside. */
        void value(Object value, int depth) {
            if (tooLong) {
                return;
            }
            boolean argument = depth == 0;
            if (value == null) {
                emit("null");
            } else if (value instanceof Throwable) {
                hiddenWhole |= argument;
                emit(value.getClass().getName());
            } else if (value instanceof char[] characters) {
                hiddenWhole |= argument;
                emit("char[" + characters.length + "]");
            } else if (value instanceof byte[] bytes) {
                hiddenWhole |= argument;
                emit("byte[" + bytes.length + "]");
            } else if (value.getClass().isArray()) {
                container(value, depth + 1);
            } else if (value instanceof Collection<?> || value instanceof Map<?, ?>) {
                if (WALKED_CONTAINERS.contains(value.getClass())) {
                    container(value, depth + 1);
                } else {
                    hiddenWhole |= argument;
                    emit(identity(value));
                }
            } else if (value instanceof Character && depth > 0) {
                emit(WITHHELD); // an element must not spell out a value one character at a time
            } else {
                String text = plain(value);
                if (argument && !byOwnText(value)) {
                    hiddenWhole = true; // its identity: none of its methods ran, its data is not printed
                } else if (argument && text == TO_STRING_FAILED) { // the constant itself, not an equal text
                    failedWhole = true;
                }
                emit(text);
            }
        }

        private void container(Object container, int level) {
            if (level > MAX_DEPTH || !path.add(container)) {
                emit(WITHHELD);
                return;
            }
            try {
                if (container instanceof Map<?, ?> map) {
                    map(map, level);
                } else if (container instanceof Collection<?> collection) {
                    elements(collection.iterator(), level);
                } else {
                    array(container, level);
                }
            } finally {
                path.remove(container);
            }
        }

        private void array(Object array, int level) {
            emit("[");
            int length = Array.getLength(array);
            for (int i = 0; i < length && !tooLong; i++) {
                if (i > 0) {
                    emit(", ");
                }
                if (i == MAX_ELEMENTS) {
                    emit(WITHHELD);
                    break;
                }
                // Array.get boxes a primitive element; a boxed primitive's toString() is its value.
                value(Array.get(array, i), level);
            }
            emit("]");
        }

        private void elements(Iterator<?> iterator, int level) {
            emit("[");
            for (int i = 0; iterator.hasNext() && !tooLong; i++) {
                if (i > 0) {
                    emit(", ");
                }
                if (i == MAX_ELEMENTS) {
                    emit(WITHHELD);
                    break;
                }
                value(iterator.next(), level);
            }
            emit("]");
        }

        private void map(Map<?, ?> map, int level) {
            emit("{");
            Iterator<? extends Map.Entry<?, ?>> entries = map.entrySet().iterator();
            for (int i = 0; entries.hasNext() && !tooLong; i++) {
                if (i > 0) {
                    emit(", ");
                }
                if (i == MAX_ELEMENTS) {
                    emit(WITHHELD);
                    break;
                }
                Map.Entry<?, ?> entry = entries.next();
                value(entry.getKey(), level);
                emit("=");
                value(entry.getValue(), level);
            }
            emit("}");
        }

        /**
         * Appends {@code text} whole if the argument's text then stays within {@value #MAX_CHARS} characters;
         * otherwise marks the whole argument too long and appends nothing more (the caller prints {@value #TOO_LONG}).
         * Never a part of {@code text}.
         */
        private void emit(String text) {
            if (tooLong) {
                return;
            }
            if (text.length() > MAX_CHARS - out.length()) {
                tooLong = true;
                return;
            }
            out.append(text);
        }

        /** Whether {@link #plain} prints {@code value} by its own text or name rather than by its identity. */
        private static boolean byOwnText(Object value) {
            return LISTED.contains(value.getClass())
                    || value instanceof Enum<?>
                    || value instanceof Class<?>
                    || value instanceof Charset
                    || value instanceof Method;
        }

        /** A value that is neither a throwable nor a container: listed, one of the four kinds, or its identity. */
        private static String plain(Object value) {
            Class<?> type = value.getClass();
            if (LISTED.contains(type)) {
                try {
                    String text = value.toString();
                    return text == null ? "null" : text;
                } catch (Throwable failure) {
                    // Deliberately silent: what was thrown may carry the argument's data.
                    return TO_STRING_FAILED;
                }
            }
            if (value instanceof Enum<?> constant) {
                return constant.name(); // final in Enum: an override of toString() never runs
            }
            if (value instanceof Class<?> named) {
                return named.getName();
            }
            if (value instanceof Charset charset) {
                return charset.name(); // final in Charset
            }
            if (value instanceof Method method) { // correction 4: Method is final; never its toString()
                return method.getDeclaringClass().getName() + "." + method.getName();
            }
            return identity(value);
        }

        /** Simple class name, {@code @}, identity hash in hexadecimal; none of the object's own methods is called. */
        private static String identity(Object value) {
            Class<?> type = value.getClass();
            String name = type.getSimpleName();
            if (name.isEmpty()) { // an anonymous or hidden class: its binary name without the package
                String binary = type.getName();
                name = binary.substring(binary.lastIndexOf('.') + 1);
            }
            return name + "@" + Integer.toHexString(System.identityHashCode(value));
        }
    }
}
